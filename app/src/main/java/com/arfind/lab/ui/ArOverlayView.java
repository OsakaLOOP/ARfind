package com.arfind.lab.ui;

import android.content.Context;
import android.graphics.*;
import android.view.View;
import com.arfind.lab.domain.Location;
import com.arfind.lab.spatial.AbsolutePoseService;
import com.arfind.lab.spatial.Transform;
import java.util.*;

/**
 * 消费级 AR 叠加层：
 * - 屏幕坐标 EMA 防抖平滑，消除手抖造成的标签跳动；
 * - 零帧内 Transform/RectF/投影缓冲区分配（直接复用 scratch 数组并计算 R^T*(p-t)），保持 60fps 渲染流畅；
 * - 地点列表更新时自动清理平滑缓存中的过期键，防止内存泄漏；
 * - 精密寻物到达反馈（< 0.65m 高亮提示“就在眼前”），焦点仅在目标变化时回调，杜绝 BottomSheet 重建风暴。
 */
public final class ArOverlayView extends View {
    public interface CrosshairFocusListener {
        void onCrosshairFocusChanged(Location focused, double distanceMeters);
    }

    public interface NavigationProximityListener {
        void onProximityUpdate(Location target, double distanceMeters, double yawDegrees, boolean arrived);
    }

    private static final float POS_EMA_ALPHA = 0.35f;
    private static final double ARRIVAL_DISTANCE_M = 0.65;

    private final Paint crosshairPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint subTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arrowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint navRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arrowPath = new Path();
    private final RectF tempRect = new RectF();
    private final float[] scratchScreen = new float[2];
    private final double[] scratchBearing = new double[2];
    private final Map<String, float[]> smoothedScreenPos = new HashMap<>();

    private List<Location> locations = List.of();
    private AbsolutePoseService.Snapshot snapshot;
    private float[] projectionMatrix;
    private Location navigatingTarget;
    private Location crosshairFocused;
    private double crosshairFocusedDist = Double.NaN;
    private CrosshairFocusListener focusListener;
    private NavigationProximityListener proximityListener;

    public ArOverlayView(Context context) {
        super(context);
        crosshairPaint.setColor(Color.WHITE);
        crosshairPaint.setStrokeWidth(UiKit.dp(context, 2));
        crosshairPaint.setStyle(Paint.Style.STROKE);

        ringPaint.setColor(Color.argb(180, 255, 255, 255));
        ringPaint.setStrokeWidth(UiKit.dp(context, 1.5f));
        ringPaint.setStyle(Paint.Style.STROKE);

        pillBgPaint.setColor(Color.argb(215, 20, 24, 30));
        pillBgPaint.setStyle(Paint.Style.FILL);

        pillStrokePaint.setColor(Color.argb(190, 96, 180, 255));
        pillStrokePaint.setStrokeWidth(UiKit.dp(context, 1.5f));
        pillStrokePaint.setStyle(Paint.Style.STROKE);

        textPaint.setColor(Color.WHITE);
        textPaint.setTextSize(UiKit.dp(context, 13));
        textPaint.setTypeface(Typeface.DEFAULT_BOLD);

        subTextPaint.setColor(Color.rgb(185, 218, 255));
        subTextPaint.setTextSize(UiKit.dp(context, 11));

        arrowPaint.setColor(Color.rgb(66, 165, 245));
        arrowPaint.setStyle(Paint.Style.FILL);

        navRingPaint.setColor(Color.rgb(76, 217, 100));
        navRingPaint.setStrokeWidth(UiKit.dp(context, 3));
        navRingPaint.setStyle(Paint.Style.STROKE);
    }

    public void setFocusListener(CrosshairFocusListener listener) {
        this.focusListener = listener;
    }

    public void setProximityListener(NavigationProximityListener listener) {
        this.proximityListener = listener;
    }

    public void setLocations(List<Location> locations) {
        this.locations = locations == null ? List.of() : List.copyOf(locations);
        if (!smoothedScreenPos.isEmpty()) {
            Set<String> activeIds = new HashSet<>(this.locations.size());
            for (Location loc : this.locations) activeIds.add(loc.id);
            smoothedScreenPos.keySet().retainAll(activeIds);
        }
        postInvalidate();
    }

    public void setNavigatingTarget(Location target) {
        this.navigatingTarget = target;
        postInvalidate();
    }

    public Location crosshairFocused() { return crosshairFocused; }
    public double crosshairFocusedDistance() { return crosshairFocusedDist; }

    public void updateFrame(AbsolutePoseService.Snapshot snap, float[] projMatrix) {
        this.snapshot = snap;
        this.projectionMatrix = projMatrix;
        postInvalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float cx = w * 0.5f;
        float cy = h * 0.5f;

        Location newFocused = null;
        double newFocusedDist = Double.NaN;
        float bestScreenDistSq = UiKit.dp(getContext(), 64);
        bestScreenDistSq *= bestScreenDistSq;

        double[] camMat = (snapshot != null && projectionMatrix != null) ? snapshot.mapFromCamera() : null;
        if (camMat != null) {
            double camX = camMat[12], camY = camMat[13], camZ = camMat[14];
            String snapMapId = snapshot.mapId();

            // 1. 投影并绘制所有已定位地点实体标签（零 Transform 分配，直接计算 R^T*(p-t)）
            for (int i = 0, n = locations.size(); i < n; i++) {
                Location loc = locations.get(i);
                if (loc.status != Location.Status.LOCATED || loc.mapFromLocation == null) continue;
                if (snapMapId != null && loc.mapId != null && !snapMapId.equals(loc.mapId)) continue;

                double lx = loc.mapFromLocation[12], ly = loc.mapFromLocation[13], lz = loc.mapFromLocation[14];
                if (!Transform.projectToScreen(camMat, lx, ly, lz, projectionMatrix, w, h, scratchScreen)) {
                    smoothedScreenPos.remove(loc.id);
                    continue;
                }

                float rawX = scratchScreen[0], rawY = scratchScreen[1];
                float[] smooth = smoothedScreenPos.get(loc.id);
                if (smooth == null) {
                    smooth = new float[]{rawX, rawY};
                    smoothedScreenPos.put(loc.id, smooth);
                } else {
                    float ddx = rawX - smooth[0], ddy = rawY - smooth[1];
                    if (ddx * ddx + ddy * ddy > 180f * 180f) {
                        smooth[0] = rawX;
                        smooth[1] = rawY;
                    } else {
                        smooth[0] += ddx * POS_EMA_ALPHA;
                        smooth[1] += ddy * POS_EMA_ALPHA;
                    }
                }

                float sx = smooth[0], sy = smooth[1];
                if (sx < -80 || sx > w + 80 || sy < -80 || sy > h + 80) continue;

                double dx = lx - camX, dy = ly - camY, dz = lz - camZ;
                double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);

                float cdx = sx - cx, cdy = sy - cy;
                float distToCrosshairSq = cdx * cdx + cdy * cdy;
                if (distToCrosshairSq < bestScreenDistSq) {
                    bestScreenDistSq = distToCrosshairSq;
                    newFocused = loc;
                    newFocusedDist = dist;
                }

                boolean isNav = navigatingTarget != null && navigatingTarget.id.equals(loc.id);
                boolean isFocused = loc == newFocused;
                drawLocationMarker(canvas, sx, sy, loc.name, UiKit.formatDistance(dist), isNav, isFocused);
            }

            // 2. 精密寻物引导（视野内目标环 + 视野外方向指针 + 近距到达反馈）
            if (navigatingTarget != null && navigatingTarget.mapFromLocation != null) {
                double tx0 = navigatingTarget.mapFromLocation[12];
                double ty0 = navigatingTarget.mapFromLocation[13];
                double tz0 = navigatingTarget.mapFromLocation[14];
                double dx = tx0 - camX, dy = ty0 - camY, dz = tz0 - camZ;
                double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);

                Transform.cameraBearingRadians(camMat, tx0, ty0, tz0, scratchBearing);
                boolean arrived = dist < ARRIVAL_DISTANCE_M;
                if (proximityListener != null) {
                    proximityListener.onProximityUpdate(navigatingTarget, dist, Math.toDegrees(scratchBearing[0]), arrived);
                }

                boolean visible = Transform.projectToScreen(camMat, tx0, ty0, tz0, projectionMatrix, w, h, scratchScreen);
                boolean inView = visible
                        && scratchScreen[0] >= UiKit.dp(getContext(), 32) && scratchScreen[0] <= w - UiKit.dp(getContext(), 32)
                        && scratchScreen[1] >= UiKit.dp(getContext(), 90) && scratchScreen[1] <= h - UiKit.dp(getContext(), 170);

                if (inView) {
                    float[] s = smoothedScreenPos.get(navigatingTarget.id);
                    float tx = s != null ? s[0] : scratchScreen[0];
                    float ty = s != null ? s[1] : scratchScreen[1];
                    navRingPaint.setColor(arrived ? Color.rgb(52, 211, 153) : Color.rgb(76, 217, 100));
                    canvas.drawCircle(tx, ty, UiKit.dp(getContext(), arrived ? 28 : 22), navRingPaint);
                } else {
                    drawNavigationArrow(canvas, w, h, scratchBearing[0]);
                }
            }
        }

        // 3. 绘制屏幕中央准心（命中地点时高亮为绿色）
        int arm = UiKit.dp(getContext(), 11);
        int gap = UiKit.dp(getContext(), 4);
        crosshairPaint.setColor(newFocused != null ? Color.rgb(76, 217, 100) : Color.WHITE);
        ringPaint.setColor(newFocused != null ? Color.rgb(76, 217, 100) : Color.argb(170, 255, 255, 255));
        canvas.drawCircle(cx, cy, UiKit.dp(getContext(), newFocused != null ? 18 : 13), ringPaint);
        canvas.drawLine(cx - arm, cy, cx - gap, cy, crosshairPaint);
        canvas.drawLine(cx + gap, cy, cx + arm, cy, crosshairPaint);
        canvas.drawLine(cx, cy - arm, cx, cy - gap, crosshairPaint);
        canvas.drawLine(cx, cy + gap, cx, cy + arm, crosshairPaint);

        // 4. 仅在聚焦地点 ID 变化或距离变化显著（> 0.15m）时通知，杜绝高频重建 BottomSheet
        boolean idChanged = (crosshairFocused == null) != (newFocused == null)
                || (crosshairFocused != null && !crosshairFocused.id.equals(newFocused.id));
        boolean distChangedSignificantly = newFocused != null && Double.isFinite(newFocusedDist)
                && (!Double.isFinite(crosshairFocusedDist) || Math.abs(newFocusedDist - crosshairFocusedDist) > 0.15);
        crosshairFocused = newFocused;
        crosshairFocusedDist = newFocusedDist;
        if ((idChanged || distChangedSignificantly) && focusListener != null) {
            focusListener.onCrosshairFocusChanged(newFocused, newFocusedDist);
        }
    }

    private void drawLocationMarker(Canvas canvas, float sx, float sy, String name, String distText,
                                    boolean isNav, boolean isFocused) {
        int padH = UiKit.dp(getContext(), 10);
        int padV = UiKit.dp(getContext(), 6);
        float nameW = textPaint.measureText(name);
        float distW = subTextPaint.measureText(distText);
        float boxW = Math.max(nameW, distW) + padH * 2;
        float boxH = UiKit.dp(getContext(), 38);

        float left = sx - boxW * 0.5f;
        float top = sy - boxH - UiKit.dp(getContext(), 12);
        tempRect.set(left, top, left + boxW, top + boxH);

        pillBgPaint.setColor(isNav ? Color.argb(232, 16, 86, 48) : Color.argb(215, 20, 24, 30));
        pillStrokePaint.setColor(isNav ? Color.rgb(76, 217, 100)
                : (isFocused ? Color.rgb(100, 220, 140) : Color.argb(180, 120, 190, 255)));

        float r = UiKit.dp(getContext(), 10);
        canvas.drawRoundRect(tempRect, r, r, pillBgPaint);
        canvas.drawRoundRect(tempRect, r, r, pillStrokePaint);
        canvas.drawText(name, left + padH, top + padV + UiKit.dp(getContext(), 12), textPaint);
        canvas.drawText(distText, left + padH, top + boxH - padV, subTextPaint);

        arrowPaint.setColor(isNav ? Color.rgb(76, 217, 100) : Color.rgb(96, 180, 255));
        canvas.drawCircle(sx, sy, UiKit.dp(getContext(), 4.5f), arrowPaint);
    }

    private void drawNavigationArrow(Canvas canvas, int w, int h, double yawRad) {
        float cx = w * 0.5f;
        float cy = h * 0.5f;
        float radius = Math.min(w, h) * 0.30f;

        float angleRad = (float) yawRad;
        float ax = cx + (float) Math.sin(angleRad) * radius;
        float ay = cy - (float) Math.cos(angleRad) * radius;
        ay = Math.max(UiKit.dp(getContext(), 135), Math.min(h - UiKit.dp(getContext(), 185), ay));

        float size = UiKit.dp(getContext(), 19);
        canvas.save();
        canvas.translate(ax, ay);
        canvas.rotate((float) Math.toDegrees(angleRad));
        arrowPath.reset();
        arrowPath.moveTo(0, -size);
        arrowPath.lineTo(size * 0.72f, size * 0.75f);
        arrowPath.lineTo(0, size * 0.35f);
        arrowPath.lineTo(-size * 0.72f, size * 0.75f);
        arrowPath.close();
        arrowPaint.setColor(Color.rgb(76, 217, 100));
        canvas.drawPath(arrowPath, arrowPaint);
        canvas.restore();
    }
}
