package com.arfind.lab.domain;
public record Item(String id,String locationId,String name,String imageUris,String metadata,long createdAt,long updatedAt,String status) {
    public Item {
        if(id==null||id.isBlank()||locationId==null||locationId.isBlank()||name==null||name.isBlank()) throw new IllegalArgumentException("物品标识、所属地点和名称不能为空");
        if (!java.util.Set.of("STORED", "TAKEN", "ACTIVE", "DELETED").contains(status)) throw new IllegalArgumentException("物品状态无效");
    }
}
