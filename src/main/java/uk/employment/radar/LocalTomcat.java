package uk.employment.radar;

import org.apache.catalina.startup.Tomcat;

import java.nio.file.*;

final class LocalTomcat {
    private LocalTomcat() {}

    static void serve(String[] args) throws Exception {
        String port = args.length > 0 ? args[0] : "8765";
        Tomcat server = new Tomcat();
        server.setBaseDir(
                Files.createDirectories(Path.of(".runtime/tomcat")).toAbsolutePath().toString());
        server.setPort(Integer.parseInt(port));
        server.getConnector().setProperty("address", "127.0.0.1");
        var context =
                server.addWebapp(
                        "/ternvane",
                        Path.of(System.getenv().getOrDefault("RADAR_WEBAPP", "target/ternvane"))
                                .toAbsolutePath()
                                .toString());
        context.addLifecycleListener(
                event -> {
                    if (org.apache.catalina.Lifecycle.CONFIGURE_START_EVENT.equals(
                            event.getType())) {
                        var jsp = context.findChild("jsp");
                        if (jsp != null) context.removeChild(jsp);
                    }
                });
        server.start();
        server.getServer().await();
    }
}
