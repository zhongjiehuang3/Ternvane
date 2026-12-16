package uk.employment.radar;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import uk.employment.radar.model.Db;
import uk.employment.radar.service.*;
import uk.employment.radar.source.*;
import static uk.employment.radar.model.Db.*;
import static uk.employment.radar.source.SponsorRegister.*;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.time.*;

class PipelineTest {
    // Isolated test database. Short fixtures exercise state changes, never production inputs.
    @TempDir Path directory;
    private Db db;
    private Official official;
    private SponsorRegister register;
    private static final String HEADER="Organisation Name,Town/City,County,Type & Rating,Route\r\n";
    private static final String FIRST=" ALT,Glasgow,,Worker (A rating),Skilled Worker\r\n";
    private static final String SECOND=" C. BECHSTEIN HALL LIMITED,London,,Worker (A rating),Skilled Worker\r\n";
    private static final String THIRD=" CAKE GLORY LTD LTD,Hayes,,Worker (A rating),Skilled Worker\r\n";
    private static final Official.Progress quiet=(name,a,b,n)->{};

    @BeforeEach void prepare() throws Exception {
        var config=Files.writeString(directory.resolve("test.properties"),
             "archive="+directory+"\ndb.url=jdbc:sqlite:"+directory.resolve("test.db")+
             "\nsponsor.minimum.rows=1\nsponsor.max.drop.percent=60\ndb.pool=4\n");
        db=new Db(new Config(config));
        official=new Official(db);
        official.register();
        register=new SponsorRegister(db,official);
    }
    @AfterEach void close(){db.close();}
    private Official.FileRef upload(String date,String body) throws Exception {
        Path file=Files.writeString(directory.resolve(date+".csv"),HEADER+body);
        String digest=Official.digest(file),name=file.getFileName().toString();
        long size=Files.size(file);
        long id=db.read(c->insert(c,"""
            INSERT INTO source_files(source_id,version_key,url,published_on,fetched_at,sha256,file_bytes,archive_path,status)
            VALUES ('sponsor',?,?,?,?,?,?,?,'ARCHIVED')
            """,name,Official.GOV,date,now(),digest,size,name));
        return new Official.FileRef(id,"sponsor",date,name,Official.GOV,digest,size,name,"ARCHIVED");
    }
    private long count(String sql) throws Exception { return db.read(c->number(c,sql)); }
    @Test void baselineDoesNotCreateEventsOrLoseUnmatched() throws Exception {
        var file=upload("2026-01-02",FIRST+SECOND+FIRST.stripLeading().replace("Glasgow","GLASGOW"));
        register.importFile(file,quiet);
        assertFalse(register.importFile(file,quiet).changed());
        assertEquals(3,count("SELECT rows_count FROM sponsor_snapshots"));
        assertEquals(2,count("SELECT a_skilled_count FROM sponsor_snapshots"));
        assertEquals(0,count("SELECT COUNT(*) FROM sponsor_status_history"));
        var service=new DailyJobs(db);
        service.calculate(LocalDate.parse(file.day()));
        service.publish(LocalDate.parse(file.day()));
        assertEquals(1,count("SELECT COUNT(*) FROM daily_intelligence_reports"));
        assertEquals(2,count("SELECT COUNT(*) FROM market_index WHERE company_number IS NULL"));
        assertEquals(0,count("SELECT COUNT(*) FROM employer_scores"));
    }
    @Test void incompleteDownloadLeavesLastSnapshotActive() throws Exception {
        register.importFile(upload("2026-01-02",FIRST+SECOND),quiet);
        var partial=upload("2026-01-03",FIRST.strip());
        assertThrows(IOException.class,()->register.importFile(partial,quiet));
        var bad=upload("2026-01-04",FIRST);
        Files.writeString(official.local(bad),HEADER+FIRST.replace("ALT","alt"));
        assertThrows(IOException.class,()->register.importFile(bad,quiet));
        assertEquals(1,count("SELECT COUNT(*) FROM sponsor_snapshots"));
        assertEquals(2,count("SELECT COUNT(*) FROM sponsor_roster WHERE end_on IS NULL"));
        assertEquals(0,count("SELECT COUNT(*) FROM sponsor_status_history"));
    }
    @Test void ratingReentryExactDateAndRollback() throws Exception {
        register.importFile(upload("2026-01-02",FIRST+SECOND),quiet);
        register.importFile(upload("2026-01-04",FIRST.replace(A,B)+THIRD),quiet);
        assertEquals(1,count("SELECT COUNT(*) FROM sponsor_status_history WHERE event_type='A_TO_B'"));
        assertEquals(1,count("SELECT COUNT(*) FROM sponsor_status_history WHERE event_type='EXIT'"));
        register.importFile(upload("2026-01-05",FIRST+SECOND+THIRD),quiet);
        assertEquals(1,count("SELECT COUNT(*) FROM sponsor_status_history WHERE event_type='REENTRY'"));
        assertEquals(1,count("SELECT COUNT(*) FROM sponsor_status_history WHERE event_type='B_TO_A'"));
        var m=new Market(db);
        var gap=new Market.Filter("2026-01-03",null,true,"a","",List.of(),List.of(),List.of(),false,25,1);
        assertFalse(db.<Boolean>read(c->m.view(c,gap).available()));
        var previous=Market.Filter.defaults("2026-01-02");
        var result=db.read(c->m.companies(c,m.view(c,previous),previous,null,false,false));
        assertEquals(2L,result.get("total"));
        new SyncService(db).rollbackSponsor();
        assertEquals(1,count("SELECT COUNT(*) FROM sponsor_roster WHERE end_on IS NULL AND a_worker=1"));
        assertEquals(2,count("SELECT COUNT(*) FROM sponsor_snapshots WHERE valid=1"));
    }
    @Test void unchangedPublicationHasNoFabricatedChange() throws Exception {
        register.importFile(upload("2026-01-02",FIRST+SECOND),quiet);
        assertFalse(register.importFile(upload("2026-01-03",SECOND+FIRST),quiet).changed());
        assertEquals(0,count("SELECT COUNT(*) FROM sponsor_status_history"));
        assertEquals(2,count("SELECT COUNT(*) FROM sponsor_snapshots"));
        assertEquals(2,count("SELECT COUNT(*) FROM sponsor_roster"));
    }
    @Test void transactionAndLockProtectPriorState() throws Exception {
        assertThrows(IllegalArgumentException.class,()->db.transaction(c->{
            update(c,"DELETE FROM data_sources");
            throw new IllegalArgumentException("rollback test");
        }));
        assertEquals(Official.PRODUCTS.size(),count("SELECT COUNT(*) FROM data_sources"));
        var sync=new SyncService(db);
        assertTrue(sync.exclusive(()->assertFalse(sync.exclusive(()->fail("concurrent writer")))));
    }
    @Test void schedulerRunsOnceForEachDueSlot() throws Exception {
        var path=Files.writeString(directory.resolve("schedule.properties"),
               "archive="+directory+"\ndb.url=jdbc:sqlite:"+directory.resolve("test.db")+
               "\nschedule.accounts=off\nschedule.basic=off\nschedule.sponsor=off\nschedule.match=off"+
               "\nschedule.charts=00:00\nschedule.report=00:00\nschedule.retry=off\n");
        try(var schedulerDb=new Db(new Config(path))) {
            Scheduler scheduler=new Scheduler(schedulerDb);
            scheduler.tick();
            scheduler.tick();
            assertEquals(2,count("SELECT COUNT(*) FROM data_sync_runs"));
        }
    }
    @Test void fileRetentionKeepsSourcesAndHistoryWithoutRedownloading() throws Exception {
        var first=upload("2026-01-02",FIRST+SECOND);
        var second=upload("2026-01-03",FIRST+SECOND+THIRD);
        var archive=Files.createDirectory(directory.resolve("sponsor"));
        for(var original:List.of(first,second)) {
            String relative="sponsor/"+original.hash().substring(0,16)+"-"+original.version();
            Files.move(official.local(original),directory.resolve(relative));
            db.read(c->update(c,"UPDATE source_files SET archive_path=? WHERE id=?",relative,original.id()));
        }
        var old=Official.ref(db.read(c->one(c,"SELECT * FROM source_files WHERE id=?",first.id())));
        var next=Official.ref(db.read(c->one(c,"SELECT * FROM source_files WHERE id=?",second.id())));
        register.importFile(old,quiet);
        assertEquals(0,official.retainLatest(),"Unparsed replacements must never cause removal");
        register.importFile(next,quiet);
        var bytes=Files.readAllBytes(official.local(next));
        Files.writeString(official.local(next),"truncated");
        assertThrows(IOException.class,official::retainLatest);
        assertTrue(Files.exists(official.local(old)));
        Files.write(official.local(next),bytes);
        assertEquals(1,official.retainLatest());
        assertEquals(0,official.retainLatest());
        assertTrue(Files.exists(official.local(next)));
        assertFalse(Files.exists(official.local(old)));
        assertEquals(2,count("SELECT COUNT(*) FROM sponsor_snapshots WHERE valid=1"));
        assertEquals(2,count("SELECT COUNT(*) FROM source_files WHERE status='PROCESSED'"));
        var archived=official.archive(new Official.Link("sponsor",LocalDate.parse(first.day()),Official.GOV,first.version()),quiet);
        assertEquals("",archived.path());
        assertEquals(first.hash(),archived.hash());
        new SyncService(db).rollbackSponsor();
        assertEquals(2,count("SELECT COUNT(*) FROM sponsor_roster WHERE end_on IS NULL"));
    }
}
