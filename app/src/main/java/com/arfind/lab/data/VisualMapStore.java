package com.arfind.lab.data;

import android.content.Context;
import android.util.AtomicFile;
import com.arfind.lab.vision.model.*;
import java.io.*;

public final class VisualMapStore {
    private final File directory;
    public VisualMapStore(Context context) { directory=new File(context.getFilesDir(),"spatial-maps"); }
    public String save(MapData map, int version) throws IOException {
        if(!directory.isDirectory()&&!directory.mkdirs()) throw new IOException("地图目录创建失败");
        File target=new File(directory,map.id+"-v"+version+".bin");
        if(version<1 || !target.getCanonicalFile().getParentFile().equals(directory.getCanonicalFile()))
            throw new IOException("地图路径或版本无效");
        AtomicFile file=new AtomicFile(target); FileOutputStream stream=file.startWrite();
        try { MapCodec.write(map,stream); file.finishWrite(stream); }
        catch(Exception e) { file.failWrite(stream); throw e; }
        return target.getName();
    }
    public MapData load(String name) throws IOException {
        File target=new File(directory,name);
        if(!target.getCanonicalFile().getParentFile().equals(directory.getCanonicalFile()))
            throw new IOException("地图路径无效");
        try(InputStream in=new AtomicFile(target).openRead()) { return MapCodec.read(in); }
    }
    public MapData importExperiment(InputStream stream) throws IOException { return MapCodec.read(stream); }
}
