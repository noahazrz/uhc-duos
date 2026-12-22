package me.uhc;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Reparte N puntos en un cuadrado maximizando la distancia al vecino mas cercano. */
final class Spread {

    record Point(double x, double z) {
        double distance(Point o) {
            return Math.hypot(x - o.x, z - o.z);
        }
    }

    private Spread() {
    }

    /** Puntos relativos al centro, dentro de [-half, half]. */
    static List<Point> generate(int count, double half, Random random) {
        List<Point> best = new ArrayList<>();
        double bestScore = -1;
        for (int attempt = 0; attempt < 40; attempt++) {
            List<Point> points = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                points.add(new Point(uniform(half, random), uniform(half, random)));
            }
            improve(points, half, random);
            double score = minDistance(points);
            if (score > bestScore) {
                bestScore = score;
                best = points;
            }
        }
        return best;
    }

    private static void improve(List<Point> points, double half, Random random) {
        double step = half;
        for (int round = 0; round < 300; round++) {
            for (int i = 0; i < points.size(); i++) {
                Point current = points.get(i);
                double currentDistance = nearest(points, i, current);
                for (int k = 0; k < 8; k++) {
                    double angle = random.nextDouble() * Math.PI * 2;
                    Point moved = new Point(
                            clamp(current.x() + Math.cos(angle) * step, half),
                            clamp(current.z() + Math.sin(angle) * step, half));
                    double distance = nearest(points, i, moved);
                    if (distance > currentDistance) {
                        current = moved;
                        currentDistance = distance;
                        points.set(i, moved);
                    }
                }
            }
            step = Math.max(1.0, step * 0.98);
        }
    }

    private static double nearest(List<Point> points, int skip, Point p) {
        double min = Double.MAX_VALUE;
        for (int j = 0; j < points.size(); j++) {
            if (j != skip) {
                min = Math.min(min, p.distance(points.get(j)));
            }
        }
        return min;
    }

    static double minDistance(List<Point> points) {
        double min = Double.MAX_VALUE;
        for (int i = 0; i < points.size(); i++) {
            min = Math.min(min, nearest(points, i, points.get(i)));
        }
        return min;
    }

    private static double uniform(double half, Random random) {
        return (random.nextDouble() * 2 - 1) * half;
    }

    private static double clamp(double value, double half) {
        return Math.max(-half, Math.min(half, value));
    }
}
