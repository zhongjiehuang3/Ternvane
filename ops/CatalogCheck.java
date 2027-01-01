package uk.employment.radar.source;

import uk.employment.radar.Config;
import uk.employment.radar.model.Db;

import java.util.List;

/** Compares the publication metadata only. No archives, ingestion or migrations. */
public final class CatalogCheck {
    public static void main(String[] args) throws Exception {
        if (!"false".equals(System.getenv("RADAR_DB_MIGRATE"))
                || System.getenv("RADAR_DISTRIBUTE_INDEX") != null) {
            throw new IllegalStateException("Use migration-free direct mode");
        }
        try (var db = new Db(new Config())) {
            var source = new Official(db);
            for (var key : List.of("sponsor", "basic", "accounts", "monthly")) {
                var base =
                        Official.PRODUCTS.stream()
                                .filter(p -> key.equals(p.id()))
                                .findFirst()
                                .orElseThrow()
                                .url();
                var peer = source.extract(key, Official.catalog(key, base));
                var local = source.discover(key);
                if (!peer.equals(local)) {
                    throw new IllegalStateException("Different publisher lists: " + key);
                }
                System.out.println(key + " matching entries " + local.size());
            }
        }
    }
}
