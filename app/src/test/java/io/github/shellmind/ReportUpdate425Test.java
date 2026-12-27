package io.github.shellmind;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;
import static io.github.shellmind.DesktopReports.*;

public class ReportUpdate425Test {
    private static JSONObject card() throws Exception {
        return new JSONObject().put("packageName","io.github.shellmind").put("versionName","4.4.1")
                .put("versionCode",98).put("size",19467361).put("sha256","a".repeat(64));
    }
    private static JSONObject frame(String id) throws Exception {
        return new JSONObject().put("reportId",id).put("title","Original title").put("text","Original text").put("update",card());
    }
    private static void reject(JSONObject value) throws Exception {
        try {new Report(frame("x").put("update",value),13);fail("Untrusted card accepted");}
        catch(IllegalArgumentException expected){}
    }
    @Test public void onlyExactCardsWithRealIntegerTypesAndNoLocationAreActionable() throws Exception {
        for(String k:new String[]{"packageName","versionName","versionCode","size","sha256"}) {
            JSONObject invalid=card();invalid.remove(k);reject(invalid);
        }
        for(String field:new String[]{"url","path","action","command","notes","ok","digest"})reject(card().put(field,"untrusted"));
        for(Object code:new Object[]{"41",41.0,35,-1,2100000001L,4294967337L,JSONObject.NULL})reject(card().put("versionCode",code));
        for(Object size:new Object[]{"100",1.2,0,268435457L,JSONObject.NULL})reject(card().put("size",size));
        for(String version:new String[]{"../other","4.2.5 ","4.2.5\n","a4.3","1".repeat(64)})reject(card().put("versionName",version));
        for(String hash:new String[]{"a".repeat(63),"Z".repeat(64),"A".repeat(64),"a".repeat(65)})reject(card().put("sha256",hash));
        reject(card().put("packageName","other.app"));
        for(Object bad:new Object[]{new JSONArray(),false,"url",JSONObject.NULL}) {
            try {new Report(frame("x").put("update",bad),11);fail();}catch(IllegalArgumentException expected){}
        }
        assertNotNull(new Report(frame("x").put("update",card().put("size",268435456L).put("versionCode",2100000000)),11).update);
    }
    @Test public void cardsPersistAcrossInboxReloadAndDoNotChangeTheOpeningProof() throws Exception {
        String pair="0".repeat(64);
        Report first=new Report(frame("first"),99);
        JSONArray saved=prepend(new JSONArray(),first);
        JSONArray restored=new JSONArray(saved.toString());
        assertSame(restored,prepend(restored,new Report(frame("first"),100)));
        String action=first.openAction(pair);
        Report reloaded=find(action,pair,restored);
        assertNotNull(reloaded);
        assertEquals(5,reloaded.update.card().length());
        assertTrue(reloaded.matches(first));
        assertEquals("手机已收",status(restored.getJSONObject(0)));
        assertTrue(markOpened(restored,"first",900));
        assertNotNull(find(action,pair,restored));
        assertTrue(confirm(restored,new JSONObject().put("type","mobile.report_ack").put("ok",true).put("reportId","first")));
        assertEquals(action,find(action,pair,restored).openAction(pair));
    }
    @Test public void notificationAlwaysOpensOneSpecificPairAndOneSpecificEntry() throws Exception {
        String a="1".repeat(64),b="2".repeat(64);
        Report first=new Report(frame("same-id"),101);
        String action=first.openAction(a);
        assertEquals(a,originalPair(action));
        for(String secret:new String[]{"Original title","Original text","same-id","4.3.8","a".repeat(64)})assertFalse(action.contains(secret));
        JSONArray rows=prepend(prepend(new JSONArray(),first),new Report(frame("latest"),102));
        assertNotEquals(first.openAction(b),action);
        assertEquals("same-id",find(action,a,rows).id);
        assertNull(find(action,b,rows));
        assertNull(find(action,a,new JSONArray()));
        assertNull(find(action,a,prepend(new JSONArray(),new Report(frame("same-id"),102))));
        assertNull(find(action,a,prepend(new JSONArray(),new Report(frame("same-id").put("text","changed"),101))));
        for(String invalid:new String[]{null,"",OPEN,OPEN+"bad",action+"x",action.toUpperCase()})assertNull(find(invalid,a,rows));
        assertTrue(pending(rows).isEmpty());
    }
    @Test public void changedOfferOrRemovedCardIsNeverADuplicate() throws Exception {
        Report r=new Report(frame("a"),18);
        JSONArray rows=prepend(new JSONArray(),r);
        for(String key:new String[]{"sha256","versionCode","versionName","size","removed"}) {
            JSONObject msg=frame("a");
            if(key.equals("removed"))msg.remove("update");
            else msg.getJSONObject("update").put(key,key.equals("sha256")?"b".repeat(64):key.equals("versionName")?"4.2.7":42);
            Report changed=new Report(msg,18);
            assertFalse(r.matches(changed));
            try {prepend(rows,changed);fail();} catch(IllegalArgumentException expected){}
            try {r.update.requireCurrent(changed.update);fail();} catch(IllegalStateException expected){}
        }
    }
    @Test public void currentOrOlderBuildCannotBeInstalledAndAChangedManifestStops() throws Exception {
        PairedUpdate.Manifest offer=PairedUpdate.Manifest.fromCard(card());
        assertTrue(offer.newer());
        PairedUpdate.Manifest remote=new PairedUpdate.Manifest(card().put("ok",true).put("notes","release"));
        offer.requireCurrent(remote);
        assertEquals(offer.identity(),remote.identity());
        assertFalse(PairedUpdate.Manifest.fromCard(card().put("versionCode",BuildConfig.VERSION_CODE)).newer());
        assertFalse(PairedUpdate.Manifest.fromCard(card().put("versionName","4.1.9")).newer());
        assertFalse(PairedUpdate.Manifest.fromCard(card().put("versionCode",36)).newer());
    }
    @Test public void inboxRotationNeverOpensAnotherEntryOrDropsAnUnconfirmedOpening() throws Exception {
        String pair="0".repeat(64);
        Report first=new Report(frame("first"),123);
        JSONArray rows=prepend(new JSONArray(),first);
        assertTrue(markOpened(rows,"first",456));
        for(int i=1;i<=MAX;i++)rows=prepend(rows,new Report(frame("id-"+i),300+i));
        assertNull(find(first.openAction(pair),pair,rows));
        assertEquals(java.util.Collections.singletonList("first"),pending(rows));
        assertEquals("手机已收",status(rows.getJSONObject(0)));
    }
    @Test public void ordinaryLegacyReportsRemainOrdinary() throws Exception {
        JSONObject msg=frame("ordinary");msg.remove("update");
        Report plain=new Report(msg,44);
        assertNull(plain.update);
        assertFalse(plain.serialize().has("update"));
        assertFalse(receipt(plain,false,false).getBoolean("notified"));
        assertFalse(receipt(plain,false,false).getBoolean("displayed"));
    }
}
