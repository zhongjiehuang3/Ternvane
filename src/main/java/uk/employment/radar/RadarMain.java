package uk.employment.radar;

import uk.employment.radar.model.Db;
import uk.employment.radar.service.*;

import java.nio.file.*;
import java.util.Arrays;

public final class RadarMain {
    private RadarMain() {}

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            throw new IllegalArgumentException(
                    "Usage: radar serve | sync <task> | once [next-wake-file] | daemon | rollback-sponsor");
        }
        if (args[0].equals("serve")) {
            LocalTomcat.serve(Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        try (Db db = new Db(new Config())) {
            switch (args[0]) {
                case "init" -> new uk.employment.radar.source.Official(db).register();
                case "sync" -> {
                    if (args.length != 2) throw new IllegalArgumentException("Enter a sync task");
                    if (!new SyncService(db).sync(args[1], null)) System.exit(1);
                }
                case "once" -> {
                    if (args.length > 2) {
                        throw new IllegalArgumentException("Usage: radar once [next-wake-file]");
                    }
                    var scheduler = new Scheduler(db);
                    Path next = args.length == 2 ? Path.of(args[1]).toAbsolutePath() : null;
                    if (next != null) Files.deleteIfExists(next);
                    var wake = scheduler.runOnce();
                    if (next != null) {
                        Path tmp = Files.createTempFile(next.getParent(), ".next-", ".tmp");
                        try {
                            Files.writeString(tmp, wake.getEpochSecond() + "\n");
                            Files.move(
                                    tmp,
                                    next,
                                    StandardCopyOption.ATOMIC_MOVE,
                                    StandardCopyOption.REPLACE_EXISTING);
                        } finally {
                            Files.deleteIfExists(tmp);
                        }
                    }
                }
                case "daemon" -> new Scheduler(db).run();
                case "rollback-sponsor" -> new SyncService(db).rollbackSponsor();
                default -> throw new IllegalArgumentException("Unknown command");
            }
        }
    }
}
