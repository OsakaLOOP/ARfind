package com.arfind.lab.domain;
import java.util.*;
public interface ItemRepository { List<Item> list(); List<Item> forLocation(String locationId); void save(Item item); }
