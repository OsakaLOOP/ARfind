package com.arfind.lab.domain;

public record SpatialMap(String id, String name, int coordinateVersion, int keyframes,
                         int points, double quality, String assetPath, String cloudAnchorId,
                         long createdAt, long updatedAt) {
    public SpatialMap {
        if (id == null || id.isBlank() || name == null || name.isBlank())
            throw new IllegalArgumentException("地图名称不能为空");
        if (coordinateVersion < 1 || keyframes < 0 || points < 0 || !Double.isFinite(quality)
                || quality < 0 || quality > 1) throw new IllegalArgumentException("地图质量或版本无效");
    }
}
