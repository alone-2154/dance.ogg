package com.noxeryn.subdance;

import com.sun.net.httpserver.HttpServer;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

public class SubDance implements ModInitializer {
    private static final int PORT = 8766;
    private static final int DANCE_TICKS = 400; // 20 seconds
    private static final String[] MODELS = {"mango", "kitten", "cat"};
    private static final ConcurrentLinkedQueue<String> QUEUE = new ConcurrentLinkedQueue<>();

    private MinecraftServer current;
    private Object level;
    private String session;
    private int ticks;
    private int dance;
    private double ax, ay, az; // where the player last stood
    private float ayaw;
    private final double[][] pos = new double[3][3];
    private final String[] last = new String[3];

    @Override
    public void onInitialize() {
        startHttp();
        ServerTickEvents.END_SERVER_TICK.register(this::tick);
    }

    // http://127.0.0.1:8766/sub?name=Ahmed  (local machine only)
    private void startHttp() {
        try {
            HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", PORT), 0);
            http.createContext("/sub", ex -> {
                String site = ex.getRequestHeaders().getFirst("Sec-Fetch-Site");
                String query = ex.getRequestURI().getRawQuery();
                boolean ok = (site == null || site.equals("none"))
                        && query != null && query.startsWith("name=") && QUEUE.size() < 100;
                if (ok) QUEUE.add(clean(query.substring(5)));
                byte[] body = (ok ? "OK" : "ERROR").getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(ok ? 200 : 400, body.length);
                ex.getResponseBody().write(body);
                ex.close();
            });
            http.start();
        } catch (IOException e) {
            System.err.println("[SubDance] Port " + PORT + " unavailable: " + e.getMessage());
        }
    }

    private static String clean(String raw) {
        String s;
        try {
            s = URLDecoder.decode(raw.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            s = raw;
        }
        s = s.replaceAll("[\\p{Cntrl}§\"\\\\]", "").trim();
        if (s.startsWith("@")) s = s.substring(1);
        return s.length() > 32 ? s.substring(0, 32) : s;
    }

    private void tick(MinecraftServer server) {
        if (server.getPlayerList().getPlayers().isEmpty()) return;
        ServerPlayer player = server.getPlayerList().getPlayers().get(0);
        UUID id = player.getUUID();
        ticks++;

        boolean jumped = Math.hypot(player.getX() - ax, player.getZ() - az) > 32;
        if (server != current || player.level() != level || jumped) {
            if (server != current) dance = 0;
            current = server;
            level = player.level();
            anchor(player);
            spawn(server, id);
        }
        if (ticks % 2 != 0) return;
        if (ticks % 100 == 0) run(server, "kill @e[tag=subdance,tag=!" + session + "]");

        String name = dance == 0 ? QUEUE.poll() : null;
        if (name != null) {
            dance = DANCE_TICKS;
            anchor(player);
            boolean own = SubDance.class.getResource("/assets/subdance/sounds/dance.ogg") != null;
            run(server, "playsound " + (own ? "subdance:dance" : "minecraft:music_disc.cat") + " record " + id);
            run(server, "title " + id + " actionbar {text:\"♫ " + name + " ♫\",color:\"gold\"}");
        }

        // follow only when the player walks away, so looking around does not move them
        if (dance == 0 && Math.hypot(player.getX() - ax, player.getZ() - az) > 1.5) anchor(player);

        double rad = Math.toRadians(ayaw);
        double fx = -Math.sin(rad), fz = Math.cos(rad);
        double forward = dance > 0 ? 4.0 : -2.5; // in front while dancing, behind otherwise

        for (int i = 0; i < 3; i++) {
            double side = (i - 1) * 1.8;
            double tx = ax + fx * forward + fz * side;
            double tz = az + fz * forward - fx * side;
            pos[i][0] += (tx - pos[i][0]) * 0.25;
            pos[i][1] += (ay - pos[i][1]) * 0.5;
            pos[i][2] += (tz - pos[i][2]) * 0.25;

            double hop = 0;
            float yaw = ayaw;
            if (dance > 0) {
                double t = ticks * 0.35 + i * 2.0;
                hop = Math.abs(Math.sin(t)) * 0.6;
                yaw = ayaw + 180;
                // swing left and right, then a full spin every 5 seconds
                int phase = ticks % 100;
                yaw += phase < 20 ? phase * 18f : (float) (Math.sin(t * 0.5) * 40);
            }
            String move = String.format(Locale.ROOT, "%.2f %.2f %.2f %.1f 0",
                    pos[i][0], pos[i][1] + hop, pos[i][2], yaw);
            if (!move.equals(last[i])) {
                run(server, "execute at " + id + " run tp @e[tag=sd_" + MODELS[i] + ",tag=" + session + "] " + move);
                last[i] = move;
            }
        }

        if (dance > 0) {
            dance -= 2;
            if (dance == 0) run(server, "stopsound " + id + " record");
        }
    }

    private void anchor(ServerPlayer player) {
        ax = player.getX();
        ay = player.getY();
        az = player.getZ();
        ayaw = player.getYRot();
    }

    private void spawn(MinecraftServer server, UUID id) {
        run(server, "kill @e[tag=subdance]");
        session = "s" + System.currentTimeMillis();
        for (int i = 0; i < 3; i++) {
            pos[i][0] = ax;
            pos[i][1] = ay;
            pos[i][2] = az;
            last[i] = null;
            String tags = "Tags:[\"subdance\",\"sd_" + MODELS[i] + "\",\"" + session + "\"]";
            try (InputStream in = SubDance.class.getResourceAsStream("/" + MODELS[i] + ".txt")) {
                if (in == null) continue;
                for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\\R")) {
                    String[] p = line.split(" ");
                    if (p.length != 7) continue;
                    run(server, "execute at " + id + " run summon minecraft:block_display ~ ~ ~ " + String.format(Locale.ROOT,
                            "{%s,teleport_duration:2,block_state:{Name:\"minecraft:%s\"},transformation:{left_rotation:[0f,0f,0f,1f],"
                            + "right_rotation:[0f,0f,0f,1f],translation:[%sf,%sf,%sf],scale:[%sf,%sf,%sf]}}",
                            tags, p[6], p[0], p[1], p[2], p[3], p[4], p[5]));
                }
            } catch (IOException e) {
                System.err.println("[SubDance] Cannot read model " + MODELS[i] + ": " + e.getMessage());
            }
        }
    }

    private static void run(MinecraftServer server, String command) {
        server.getCommands().performPrefixedCommand(
                server.createCommandSourceStack().withSuppressedOutput(), command);
    }
}
