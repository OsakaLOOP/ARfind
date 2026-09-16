package com.arfind.lab.domain;

public final class Location {
    public enum Status { DRAFT, LOCATED, NEEDS_RELOCALIZATION, ARCHIVED }
    public final String id,name,coverImageUri,metadata,mapId,poseSource;
    public final long createdAt,updatedAt; public final double[] mapFromLocation;
    public final double[] covariance6x6; public final int coordinateVersion; public final double poseConfidence;
    public final Status status;
    public Location(String id,String name,String coverImageUri,String metadata,long createdAt,long updatedAt,String mapId,double[] pose,double[] covariance,int version,String source,double confidence,Status status){
        if(id==null||id.isBlank()||name==null||name.isBlank()) throw new IllegalArgumentException("地点标识和名称不能为空");
        if(pose!=null&&pose.length!=16) throw new IllegalArgumentException("位姿矩阵必须为 4x4");
        if(!Double.isFinite(confidence)||confidence<0||confidence>1||version<0) throw new IllegalArgumentException("位置置信度或版本无效");
        if(pose!=null) for(double v:pose) if(!Double.isFinite(v)) throw new IllegalArgumentException("位姿包含无效数值");
        if(status==Status.LOCATED&&(pose==null||mapId==null||mapId.isBlank()||version<1)) throw new IllegalArgumentException("已定位地点需要地图和位姿");
        this.id=id;this.name=name;this.coverImageUri=coverImageUri;this.metadata=metadata;this.createdAt=createdAt;this.updatedAt=updatedAt;this.mapId=mapId;this.mapFromLocation=pose==null?null:pose.clone();this.covariance6x6=covariance==null?new double[36]:covariance.clone();this.coordinateVersion=version;this.poseSource=source;this.poseConfidence=confidence;this.status=status==null?Status.DRAFT:status;
        if(this.covariance6x6.length!=36) throw new IllegalArgumentException("协方差必须为 6x6");
    }
}
