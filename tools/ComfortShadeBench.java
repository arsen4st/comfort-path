import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.util.*;
import java.io.*;
import java.nio.file.*;
import java.time.Instant;
import kg.comfort.path.*;
import kotlin.Unit;

public final class ComfortShadeBench {
    public static void main(String[] args) throws Exception {
        Gson gson = new Gson();
        List<Obstacle> obstacles;
        Answer route;
        try (Reader reader = Files.newBufferedReader(Paths.get(args[0]))) {
            obstacles = gson.fromJson(reader, TypeToken.getParameterized(List.class, Obstacle.class).getType());
        }
        try (Reader reader = Files.newBufferedReader(Paths.get(args[1]))) {
            route = gson.fromJson(reader, Answer.class);
        }
        List<Answer> candidates = new ArrayList<>();
        candidates.add(route);
        candidates.addAll(route.getAlternates());
        List<Walk> walks = new ArrayList<>();
        for (Answer answer : candidates) {
            List<Point> points = new ArrayList<>();
            for (Leg leg : answer.getTrip().getLegs()) points.addAll(ShadowKt.decode(leg.getShape()));
            walks.add(new Walk(points, answer.getTrip().getSummary().getTime(),
                answer.getTrip().getSummary().getLength(), 0.0, 0.0, 0.0));
        }
        Shadow engine = new Shadow(obstacles);
        long start = Instant.parse("2026-12-01T07:00:00Z").getEpochSecond();
        double checksum = 0;
        for (int iteration = -5; iteration < 30; iteration++) {
            long t = System.nanoTime();
            for (Walk walk : walks) checksum += engine.score(walk,start + iteration * 60,() -> Unit.INSTANCE).getShade();
            double ms = (System.nanoTime() - t) / 1e6;
            if (iteration >= 0) System.out.printf(Locale.ROOT,"%d,%.4f%n",iteration + 1,ms);
        }
        System.err.println("checksum " + checksum + " candidates " + walks.size() + " obstacles " + obstacles.size());
    }
}
