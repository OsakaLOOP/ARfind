package com.arfind.lab.domain;
public record ItemEvent(String id,String itemId,String type,long occurredAt,String fromLocationId,String toLocationId,String note,String source) {
    public enum Type { ADDED, EDITED, MOVED, TAKEN, RETURNED, DELETED }
    public ItemEvent {
        if (id == null || id.isBlank() || itemId == null || itemId.isBlank() || occurredAt < 0 || source == null || source.isBlank()) throw new IllegalArgumentException("物品事件字段无效");
        Type.valueOf(type);
    }
}
