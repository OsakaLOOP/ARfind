package com.arfind.lab.core;

import java.util.Objects;

/** 参考窗口使用固定的地图与 Session 对齐关系，各帧位姿独立计算。 */
public final class ReferenceFrame {
    public final Transform mapFromWorld;

    public ReferenceFrame(Transform mapFromWorld) {
        this.mapFromWorld=Objects.requireNonNull(mapFromWorld,"缺少地图与 Session 对齐关系");
    }

    public static ReferenceFrame fromLocalization(Transform mapFromCamera,Transform worldFromCamera) {
        return new ReferenceFrame(mapFromCamera.times(worldFromCamera.inverse()));
    }

    public Transform cameraPose(Transform worldFromCamera) {
        return mapFromWorld.times(worldFromCamera);
    }
}
