package com.arfind.lab;
import com.arfind.lab.domain.*; import org.junit.Test; import static org.junit.Assert.*;
public final class DomainTest {
 @Test public void locationRepositoryArchivesWithoutDeleting(){ InMemoryRepositories.Locations r=new InMemoryRepositories.Locations(); Location l=new Location("l","柜子",null,"",1,1,null,null,null,0,null,0,Location.Status.DRAFT); r.save(l); r.archive("l"); assertEquals(Location.Status.ARCHIVED,r.get("l").get().status); }
 @Test public void itemsFilterByLocation(){ InMemoryRepositories.Items r=new InMemoryRepositories.Items(); r.save(new Item("i","l","书",null,null,1,1,"ACTIVE")); r.save(new Item("j","x","杯",null,null,1,1,"ACTIVE")); assertEquals(1,r.forLocation("l").size()); }
}
