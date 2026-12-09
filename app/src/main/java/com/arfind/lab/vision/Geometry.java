package com.arfind.lab.vision;

import com.arfind.lab.vision.model.*;
import com.arfind.lab.spatial.Transform;
import org.opencv.calib3d.Calib3d;
import org.opencv.core.*;
import java.util.*;

public final class Geometry {
    private Geometry() {}
    public static int triangulate(MapData.Keyframe a,MapData.Keyframe b,List<LightGlueEngine.Match> matches) {
        if(matches.size()<8 || a.mapFromCamera.distance(b.mapFromCamera)<0.06) return 0;
        Transform va=Transform.opticalFlip().times(a.mapFromCamera.inverse());
        Transform vb=Transform.opticalFlip().times(b.mapFromCamera.inverse());
        try(Mats mats=new Mats()) {
            Mat pa=mats.add(projection(va)),pb=mats.add(projection(vb));
            Mat ka=mats.add(new Mat(2,matches.size(),CvType.CV_64F));
            Mat kb=mats.add(new Mat(2,matches.size(),CvType.CV_64F));
            for(int i=0;i<matches.size();i++) {
                LightGlueEngine.Match match=matches.get(i);
                float[] x=a.features.keypoints[match.a],y=b.features.keypoints[match.b];
                ka.put(0,i,(x[0]-a.cx)/a.fx); ka.put(1,i,(x[1]-a.cy)/a.fy);
                kb.put(0,i,(y[0]-b.cx)/b.fx); kb.put(1,i,(y[1]-b.cy)/b.fy);
            }
            Mat homogeneous=mats.add(new Mat());
            Calib3d.triangulatePoints(pa,pb,ka,kb,homogeneous);
            int added=0;
            for(int i=0;i<matches.size();i++) {
                double w=homogeneous.get(3,i)[0]; if(Math.abs(w)<1e-9) continue;
                double[] p={homogeneous.get(0,i)[0]/w,homogeneous.get(1,i)[0]/w,homogeneous.get(2,i)[0]/w};
                if(!Double.isFinite(p[0])||!Double.isFinite(p[1])||!Double.isFinite(p[2])) continue;
                double[] ca=va.point(p[0],p[1],p[2]),cb=vb.point(p[0],p[1],p[2]);
                if(ca[2]<0.15||cb[2]<0.15||ca[2]>12||cb[2]>12) continue;
                LightGlueEngine.Match match=matches.get(i);
                if(error(ca,a.fx,a.fy,a.cx,a.cy,a.features.keypoints[match.a])>2.0 ||
                   error(cb,b.fx,b.fy,b.cx,b.cy,b.features.keypoints[match.b])>2.0) continue;
                double[] da={p[0]-a.mapFromCamera.m[12],p[1]-a.mapFromCamera.m[13],p[2]-a.mapFromCamera.m[14]};
                double[] db={p[0]-b.mapFromCamera.m[12],p[1]-b.mapFromCamera.m[13],p[2]-b.mapFromCamera.m[14]};
                double cos=dot(da,db)/Math.sqrt(dot(da,da)*dot(db,db));
                if(cos>Math.cos(Math.toRadians(1.5))) continue;
                if(a.points[match.a]==null) { a.points[match.a]=p; added++; }
                if(b.points[match.b]==null) { b.points[match.b]=p.clone(); added++; }
            }
            return added;
        }
    }
    public static Solution solve(List<double[]> points,List<float[]> pixels,Observation observation) {
        if(points.size()<12) return null;
        try(Mats mats=new Mats()) {
            MatOfPoint3f object=mats.add(new MatOfPoint3f());
            MatOfPoint2f image=mats.add(new MatOfPoint2f());
            Point3[] world=new Point3[points.size()]; Point[] screen=new Point[points.size()];
            for(int i=0;i<world.length;i++) { double[] p=points.get(i); float[] k=pixels.get(i); world[i]=new Point3(p); screen[i]=new Point(k[0],k[1]); }
            object.fromArray(world); image.fromArray(screen);
            Mat camera=mats.add(Mat.eye(3,3,CvType.CV_64F));
            camera.put(0,0,observation.fx); camera.put(1,1,observation.fy); camera.put(0,2,observation.cx); camera.put(1,2,observation.cy);
            MatOfDouble distortion=mats.add(new MatOfDouble(0,0,0,0));
            Mat rvec=mats.add(new Mat()),tvec=mats.add(new Mat()),inliers=mats.add(new Mat());
            boolean found=Calib3d.solvePnPRansac(object,image,camera,distortion,rvec,tvec,false,300,3f,0.999,inliers,Calib3d.SOLVEPNP_EPNP);
            int n=inliers.rows(); if(!found||n<12||n<points.size()*0.35) return null;
            Point3[] iw=new Point3[n]; Point[] ip=new Point[n];
            double minX=Double.POSITIVE_INFINITY,maxX=0,minY=Double.POSITIVE_INFINITY,maxY=0;
            for(int i=0;i<n;i++) { int idx=(int)inliers.get(i,0)[0]; iw[i]=world[idx]; ip[i]=screen[idx]; minX=Math.min(minX,ip[i].x); maxX=Math.max(maxX,ip[i].x); minY=Math.min(minY,ip[i].y); maxY=Math.max(maxY,ip[i].y); }
            double coverage=(maxX-minX)*(maxY-minY)/(observation.width*observation.height);
            if(coverage<0.03) return null;
            MatOfPoint3f iwMat=mats.add(new MatOfPoint3f(iw)); MatOfPoint2f ipMat=mats.add(new MatOfPoint2f(ip));
            Calib3d.solvePnPRefineLM(iwMat,ipMat,camera,distortion,rvec,tvec);
            Mat rotation=mats.add(new Mat()); Calib3d.Rodrigues(rvec,rotation);
            double[] matrix=Transform.identity().m;
            for(int c=0;c<3;c++) for(int r=0;r<3;r++) matrix[c*4+r]=rotation.get(r,c)[0];
            for(int r=0;r<3;r++) matrix[12+r]=tvec.get(r,0)[0];
            Transform opticalFromMap=new Transform(matrix);
            double[] errors=new double[n]; double sum=0;
            for(int i=0;i<n;i++) {
                double[] p=opticalFromMap.point(iw[i].x,iw[i].y,iw[i].z);
                if(p[2]<=0) return null;
                errors[i]=error(p,observation.fx,observation.fy,observation.cx,observation.cy,new float[]{(float)ip[i].x,(float)ip[i].y});
                sum+=errors[i]*errors[i];
            }
            Arrays.sort(errors); double rms=Math.sqrt(sum/n);
            if(!Double.isFinite(rms)||rms>2.5||errors[(int)Math.floor((n-1)*0.9)]>4.0) return null;
            // 提取各内点在相机坐标系下的中位深度与三维点空间展宽
            double[] depths=new double[n];
            double minWkX=Double.POSITIVE_INFINITY,maxWkX=Double.NEGATIVE_INFINITY;
            double minWkY=Double.POSITIVE_INFINITY,maxWkY=Double.NEGATIVE_INFINITY;
            double minWkZ=Double.POSITIVE_INFINITY,maxWkZ=Double.NEGATIVE_INFINITY;
            double sumU=0,sumV=0;
            for(int i=0;i<n;i++) {
                double[] p=opticalFromMap.point(iw[i].x,iw[i].y,iw[i].z);
                depths[i]=p[2];
                minWkX=Math.min(minWkX,iw[i].x); maxWkX=Math.max(maxWkX,iw[i].x);
                minWkY=Math.min(minWkY,iw[i].y); maxWkY=Math.max(maxWkY,iw[i].y);
                minWkZ=Math.min(minWkZ,iw[i].z); maxWkZ=Math.max(maxWkZ,iw[i].z);
                sumU+=(ip[i].x-observation.cx)/observation.fx;
                sumV+=(ip[i].y-observation.cy)/observation.fy;
            }
            Arrays.sort(depths);
            double medianDepth=Math.max(0.15,depths[n/2]);
            double meanU=sumU/n,meanV=sumV/n;
            double varU=0,varV=0;
            for(int i=0;i<n;i++) {
                double u=(ip[i].x-observation.cx)/observation.fx-meanU;
                double v=(ip[i].y-observation.cy)/observation.fy-meanV;
                varU+=u*u; varV+=v*v;
            }
            double angularSpread=Math.sqrt(Math.max(1e-4,(varU+varV)/n));
            double outlierRatio=Math.max(0.0,1.0-(double)n/points.size());

            // 轴向展宽归一化比例
            double dx=Math.max(0.05,maxWkX-minWkX);
            double dy=Math.max(0.05,maxWkY-minWkY);
            double dz=Math.max(0.05,maxWkZ-minWkZ);
            double dMean=(dx+dy+dz)/3.0;
            double scaleX=Math.max(0.2,Math.min(5.0,dMean/dx));
            double scaleY=Math.max(0.2,Math.min(5.0,dMean/dy));
            double scaleZ=Math.max(0.2,Math.min(5.0,dMean/dz));

            // 像面角方差 (rad^2)
            double pixelAngleVar=(rms*rms)/(observation.fx*observation.fy);
            double translationVar=Math.max(1e-7,pixelAngleVar*medianDepth*medianDepth/Math.max(1,n)/Math.max(0.03,coverage)*(1.0+2.0*outlierRatio));
            double rotationVar=Math.max(1e-7,pixelAngleVar/(Math.max(1,n)*Math.max(0.005,angularSpread*angularSpread))*(1.0+2.0*outlierRatio));

            double[] covariance=new double[36];
            covariance[0]=translationVar*scaleX;
            covariance[7]=translationVar*scaleY;
            covariance[14]=translationVar*scaleZ;
            covariance[21]=rotationVar;
            covariance[28]=rotationVar;
            covariance[35]=rotationVar;
            return new Solution(opticalFromMap.inverse().times(Transform.opticalFlip()),points.size(),n,rms,coverage,covariance);
        } catch(CvException|IllegalArgumentException e) { return null; }
    }
    private static Mat projection(Transform pose) {
        Mat matrix=new Mat(3,4,CvType.CV_64F);
        for(int c=0;c<4;c++) for(int r=0;r<3;r++) matrix.put(r,c,pose.m[c*4+r]);
        return matrix;
    }
    private static double error(double[] p,double fx,double fy,double cx,double cy,float[] key) {
        return Math.hypot(fx*p[0]/p[2]+cx-key[0],fy*p[1]/p[2]+cy-key[1]);
    }
    private static double dot(double[] a,double[] b) { return a[0]*b[0]+a[1]*b[1]+a[2]*b[2]; }
    public static final class Solution {
        public final Transform mapFromCamera;
        public final int matches,inliers;
        public final double reprojectionRms,coverage;
        public final double[] covariance6x6;
        public Solution(Transform pose,int matches,int inliers,double rms,double coverage) { this(pose,matches,inliers,rms,coverage,identityCovariance()); }
        public Solution(Transform pose,int matches,int inliers,double rms,double coverage,double[] covariance) { mapFromCamera=pose; this.matches=matches; this.inliers=inliers; reprojectionRms=rms; this.coverage=coverage; covariance6x6=covariance.clone(); }
        private static double[] identityCovariance() { double[] c=new double[36]; for(int i=0;i<6;i++) c[i*6+i]=1; return c; }
    }
    private static final class Mats implements AutoCloseable {
        private final List<Mat> values=new ArrayList<>();
        <T extends Mat> T add(T mat) { values.add(mat); return mat; }
        public void close() { for(Mat mat:values) mat.release(); }
    }
}
