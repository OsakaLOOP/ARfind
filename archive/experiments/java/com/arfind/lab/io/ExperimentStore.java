package com.arfind.lab.io;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.AtomicFile;
import com.arfind.lab.core.*;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;

public final class ExperimentStore {
    public final File root;
    public ExperimentStore(Context context) throws IOException {
        root=new File(context.getFilesDir(),"experiments"); ensure(root);
    }
    public synchronized void saveMap(MapData map) throws Exception {
        File folder=new File(root,"maps/"+map.id); ensure(folder);
        AtomicFile file=new AtomicFile(new File(folder,"map.bin"));
        FileOutputStream stream=file.startWrite();
        try { MapCodec.write(map,stream); file.finishWrite(stream); }
        catch(Exception e) { file.failWrite(stream); throw e; }
        writeJson(new File(root,"active.json"),new JSONObject().put("map_id",map.id));
    }
    public synchronized MapData loadMap() throws Exception {
        File active=new File(root,"active.json"); if(!active.exists()) return null;
        String id=readJson(active).getString("map_id"); UUID.fromString(id);
        try(InputStream in=new AtomicFile(new File(root,"maps/"+id+"/map.bin")).openRead()) { return MapCodec.read(in); }
    }
    public synchronized void saveReference(JSONObject reference) throws Exception { writeJson(new File(root,"reference.json"),reference); }
    public synchronized JSONObject loadReference(String mapId) throws Exception {
        File file=new File(root,"reference.json"); if(!file.exists()) return null;
        JSONObject ref=readJson(file); return mapId.equals(ref.optString("map_id"))?ref:null;
    }
    public File trialDirectory(String id) throws IOException { File dir=new File(root,"trials/"+id); ensure(dir); return dir; }
    public synchronized void saveTrial(String id,JSONObject result) throws Exception { writeJson(new File(trialDirectory(id),"result.json"),result); }
    public List<JSONObject> readTrials() throws Exception {
        List<JSONObject> values=new ArrayList<>(); File[] folders=new File(root,"trials").listFiles();
        if(folders==null) return values;
        for(File folder:folders) {
            File file=new File(folder,"result.json"); if(!file.exists()) continue;
            try { synchronized(this) { values.add(readJson(file)); } }
            catch(Exception e) { android.util.Log.e("ARfind","试次读取失败："+folder.getName(),e); }
        }
        values.sort(Comparator.comparingLong((JSONObject r)->r.optLong("created_wall_ms")).reversed());
        return values;
    }
    public JSONObject latestRound(String mapId) throws Exception {
        for(JSONObject value:readTrials()) if(mapId.equals(value.optString("map_id"))&&value.optInt("schema_version")>=2) return value;
        return null;
    }
    public JSONObject latestSuccessfulRound(String mapId) throws Exception {
        for(JSONObject value:readTrials()) if(mapId.equals(value.optString("map_id"))&&value.optInt("schema_version")>=2
            &&"localized".equals(value.optString("status"))&&value.optJSONObject("map_from_camera")!=null) return value;
        return null;
    }
    public void saveImage(File folder,String name,Observation observation) throws IOException {
        ensure(folder); int[] pixels=new int[observation.gray.length];
        for(int i=0;i<pixels.length;i++) { int y=observation.gray[i]&255; pixels[i]=0xff000000|(y<<16)|(y<<8)|y; }
        Bitmap image=Bitmap.createBitmap(pixels,observation.width,observation.height,Bitmap.Config.ARGB_8888);
        try(OutputStream out=new FileOutputStream(new File(folder,name+".jpg"))) { if(!image.compress(Bitmap.CompressFormat.JPEG,92,out)) throw new IOException("图像编码失败"); }
        finally { image.recycle(); }
    }
    public synchronized void export(OutputStream output) throws IOException {
        try(ZipOutputStream zip=new ZipOutputStream(new BufferedOutputStream(output),StandardCharsets.UTF_8)) { addZip(root,root,zip); }
    }
    private void addZip(File base,File file,ZipOutputStream zip) throws IOException {
        if(file.isDirectory()) {
            File[] children=file.listFiles(); if(children==null) throw new IOException("实验目录无法读取");
            Arrays.sort(children,Comparator.comparing(File::getName)); for(File child:children) addZip(base,child,zip);
        } else if(!file.getName().endsWith(".bak")&&!file.getName().endsWith(".new")) {
            zip.putNextEntry(new ZipEntry(base.toPath().relativize(file.toPath()).toString().replace('\\','/')));
            try(InputStream in=new FileInputStream(file)) { IoUtil.copy(in,zip); } zip.closeEntry();
        }
    }
    public static JSONArray array(double[] values) throws JSONException { JSONArray a=new JSONArray(); for(double v:values) a.put(v); return a; }
    public static JSONObject pose(Transform t) throws JSONException {
        return new JSONObject().put("matrix_column_major",array(t.m)).put("translation_m",new JSONArray(new double[]{t.m[12],t.m[13],t.m[14]})).put("quaternion_xyzw",array(t.quaternion()));
    }
    public static Transform readPose(JSONObject value) throws JSONException {
        JSONArray a=value.getJSONArray("matrix_column_major"); double[] m=new double[16]; for(int i=0;i<16;i++) m[i]=a.getDouble(i); return new Transform(m);
    }
    public static JSONObject readJson(File file) throws Exception {
        try(InputStream in=new AtomicFile(file).openRead()) { return new JSONObject(new String(IoUtil.readAll(in),StandardCharsets.UTF_8)); }
    }
    public static void writeJson(File path,JSONObject value) throws Exception {
        ensure(path.getParentFile()); AtomicFile file=new AtomicFile(path); FileOutputStream stream=file.startWrite();
        try { stream.write(value.toString(2).getBytes(StandardCharsets.UTF_8)); file.finishWrite(stream); }
        catch(Exception e) { file.failWrite(stream); throw e; }
    }
    private static void ensure(File folder) throws IOException { if(!folder.exists()&&!folder.mkdirs()) throw new IOException("目录创建失败："+folder); }
}
