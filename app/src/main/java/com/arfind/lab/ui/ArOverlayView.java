package com.arfind.lab.ui;

import android.content.Context;
import android.graphics.*;
import android.view.View;
import com.arfind.lab.domain.Location;
import com.arfind.lab.spatial.AbsolutePoseService;
import com.arfind.lab.spatial.Transform;
import java.util.*;

/**
 * AR 叠加层视图：实时将已定位地点投影至屏幕坐标，渲染地点实体标记、中央准心命中反馈与导航方向箭头。
 */
public final class ArOverlayView extends View {
    public interface CrosshairFocusListener {
        void onCrosshairFocusChanged(Location focused, double distanceMeters);
    }

    private final Paint crosshairPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint subTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arrowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint navRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arrowPath = new Path();

    private List<Location> locations = List.of();
    private AbsolutePoseService.Snapshot snapshot;
    private float[] projectionMatrix;
    private Location navigatingTarget;
    private Location crosshairFocused;
    private double crosshairFocusedDist = Double.NaN;
    private CrosshairFocusListener focusListener;

    public ArOverlayView(Context context) {
        super(context);
        crosshairPaint.setColor(Color.WHITE);
        crosshairPaint.setStrokeWidth(UiKit.dp(context, 2));
        crosshairPaint.setStyle(Paint.Style.STROKE);

        ringPaint.setColor(Color.argb(180, 255, 255, 255));
        ringPaint.setStrokeWidth(UiKit.dp(context, 1.5f));
        ringPaint.setStyle(Paint.Style.STROKE);

        pillBgPaint.setColor(Color.argb(205, 22, 26, 32));
        pillBgPaint.setStyle(Paint.Style.FILL);

        pillStrokePaint.setColor(Color.argb(190, 96, 180, 255));
        pillStrokePaint.setStrokeWidth(UiKit.dp(context, 1.5f));
        pillStrokePaint.setStyle(Paint.Style.STROKE);

        textPaint.setColor(Color.WHITE);
        textPaint.setTextSize(UiKit.dp(context, 13));
        textPaint.setTypeface(Typeface.DEFAULT_BOLD);

        subTextPaint.setColor(Color.rgb(185, 215, 255));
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

    public void setLocations(List<Location> locations) {
        this.locations = locations == null ? List.of() : List.copyOf(locations);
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

        float cx = w / 2f;
        float cy = h / 2f;

        Location newFocused = null;
        double newFocusedDist = Double.NaN;
        float bestScreenDist = UiKit.dp(getContext(), 60);

        if (snapshot != null && snapshot.mapFromCamera() != null && projectionMatrix != null) {
            Transform cam = new Transform(snapshot.mapFromCamera());

            // 1. 投影并绘制所有已定位地点实体标签
            for (Location loc : locations) {
                if (loc.status != Location.Status.LOCATED || loc.mapFromLocation == null) continue;
                if (snapshot.mapId() != null && loc.mapId != null && !snapshot.mapId().equals(loc.mapId)) continue;

                double[] point = new double[]{loc.mapFromLocation[12], loc.mapFromLocation[13], loc.mapFromLocation[14]};
                double dist = cam.distance(new Transform(loc.mapFromLocation));
                float[] screen = Transform.projectToScreen(cam, point, projectionMatrix, w, h);
                if (screen == null) continue;

                float sx = screen[0], sy = screen[1];
                if (sx < -80 || sx > w + 80 || sy < -80 || sy > h + 80) continue;

                float distToCrosshair = (float) Math.hypot(sx - cx, sy - cy);
                if (distToCrosshair < bestScreenDist) {
                    bestScreenDist = distToCrosshair;
                    newFocused = loc;
                    newFocusedDist = dist;
                }

                boolean isNav = navigatingTarget != null && navigatingTarget.id.equals(loc.id);
                boolean isFocused = loc == newFocused;
                drawLocationMarker(canvas, sx, sy, loc.name, UiKit.formatDistance(dist), isNav, isFocused);
            }

            // 2. 绘制导航方向指引（视野内靶标环 + 视野外边缘旋转方向箭头）
            if (navigatingTarget != null && navigatingTarget.mapFromLocation != null) {
                double[] targetPt = new double[]{
                        navigatingTarget.mapFromLocation[12],
                        navigatingTarget.mapFromLocation[13],
                        navigatingTarget.mapFromLocation[14]
                };
                double dist = cam.distance(new Transform(navigatingTarget.mapFromLocation));
                float[] screen = Transform.projectToScreen(cam, targetPt, projectionMatrix, w, h);
                boolean inView = screen != null
                        && screen[0] >= UiKit.dp(getContext(), 32) && screen[0] <= w - UiKit.dp(getContext(), 32)
                        && screen[1] >= UiKit.dp(getContext(), 90) && screen[1] <= h - UiKit.dp(getContext(), 160);

                if (inView) {
                    canvas.drawCircle(screen[0], screen[1], UiKit.dp(getContext(), 22), navRingPaint);
                } else {
                    double[] bearing = Transform.cameraBearingRadians(cam, targetPt);
                    drawNavigationArrow(canvas, w, h, bearing[0], bearing[1], navigatingTarget.name, dist);
                }
            }
        }

        // 3. 绘制屏幕中央准心（命中地点时高亮为绿色圆环）
        int arm = UiKit.dp(getContext(), 12);
        int gap = UiKit.dp(getContext(), 4);
        crosshairPaint.setColor(newFocused != null ? Color.rgb(76, 217, 100) : Color.WHITE);
        ringPaint.setColor(newFocused != null ? Color.rgb(76, 217, 100) : Color.argb(170, 255, 255, 255));
        canvas.drawCircle(cx, cy, UiKit.dp(getContext(), newFocused != null ? 18 : 14), ringPaint);
        canvas.drawLine(cx - arm, cy, cx - gap, cy, crosshairPaint);
        canvas.drawLine(cx + gap, cy, cx + arm, cy, crosshairPaint);
        canvas.drawLine(cx, cy - arm, cx, cy - gap, crosshairPaint);
        canvas.drawLine(cx, cy + gap, cx, cy + arm, crosshairPaint);

        // 4. 回调通知准心聚焦状态变化
        boolean changed = (crosshairFocused == null) != (newFocused == null)
                || (crosshairFocused != null && !crosshairFocused.id.equals(newFocused.id))
                || (Double.isFinite(newFocusedDist) && (!Double.isFinite(crosshairFocusedDist)
                || Math.abs(newFocusedDist - crosshairFocusedDist) > 0.05));
        crosshairFocused = newFocused;
        crosshairFocusedDist = newFocusedDist;
        if (changed && focusListener != null) {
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

        float left = sx - boxW / 2f;
        float top = sy - boxH - UiKit.dp(getContext(), 12);
        RectF rect = new RectF(left, top, left + boxW, top + boxH);

        pillBgPaint.setColor(isNav ? Color.argb(230, 18, 86, 48) : Color.argb(205, 22, 26, 32));
        pillStrokePaint.setColor(isNav ? Color.rgb(76, 217, 100)
                : (isFocused ? Color.rgb(100, 220, 140) : Color.argb(180, 120, 190, 255)));

        canvas.drawRoundRect(rect, UiKit.dp(getContext(), 10), UiKit.dp(getContext(), 10), pillBgPaint);
        canvas.drawRoundRect(rect, UiKit.dp(getContext(), 10), UiKit.dp(getContext(), 10), pillStrokePaint);
        canvas.drawText(name, left + padH, top + padV + UiKit.dp(getContext(), 12), textPaint);
        canvas.drawText(distText, left + padH, top + boxH - padV, subTextPaint);

        // 锚点圆点
        canvas.drawCircle(sx, sy, UiKit.dp(getContext(), 5), arrowPaint);
    }

    private void drawNavigationArrow(Canvas canvas, int w, int h, double yawRad, double pitchRad,
                                     String targetName, double distMeters) {
        float cx = w / 2f;
        float cy = h / 2f;
        float radius = Math.min(w, h) * 0.32f;

        // 水平方向映射到屏幕平面角度（yaw=0 正上方，yaw>0 向右，yaw<0 向左）
        float angleRad = (float) yawRad;
        float ax = cx + (float) Math.sin(angleRad) * radius;
        float ay = cy - (float) Math.cos(angleRad) * radius;
        ay = Math.max(UiKit.dp(getContext(), 120), Math.min(h - UiKit.dp(getContext(), 180), ay));

        float size = UiKit.dp(getContext(), 18);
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

        String turnCue;
        double deg = Math.toDegrees(yawRad);
        if (Math.abs(deg) > 135) turnCue = "请转身";
        else if (deg > 20) turnCue = "向右转 " + Math.round(deg) + "°";
        else if (deg < -20) turnCue = "向左转 " + Math.round(-deg) + "°";
        else turnCue = "沿正前方前进";

        String label = "导航至 " + targetName + " · " + UiKit.formatDistance(distMeters) + " · " + turnCue;
        float tw = textPaint.measureText(label);
        int pad = UiKit.dp(getContext(), 12);
        float top = UiKit.dp(getContext(), 108);
        RectF bg = new RectF(cx - tw / 2f - pad, top, cx + tw / 2f + pad, top + UiKit.dp(getContext(), 34));
        pillBgPaint.setColor(Color.argb(225, 16, 70, 42));
        pillStrokePaint.setColor(Color.rgb(76, 217, 100));
        canvas.drawRoundRect(bg, UiKit.dp(getContext(), 17), UiKit.dp(getContext(), 17), pillBgPaint);
        canvas.drawRoundRect(bg, UiKit.dp(getContext(), 17), UiKit.dp(getContext(), 17), pillStrokePaint);
        canvas.drawText(label, cx - tw / 2f, top + UiKit.dp(getContext(), 22), textPaint);
    }
}
