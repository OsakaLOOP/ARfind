package com.arfind.lab.domain;
import java.util.*;
public interface LocationRepository { List<Location> list(); Optional<Location> get(String id); void save(Location location); void archive(String id); }
