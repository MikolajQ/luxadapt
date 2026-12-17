// Evaluates Learner on exported data: java Harness <factory.csv> <corrections.csv> ["param=value;..."]
// corrections.csv: time_ms,lux,nits,previous_nits,user_set (see app/src/test/resources for the curve format)
import io.github.mikolajq.luxadapt.Learner;
import io.github.mikolajq.luxadapt.Learner.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** Fits the model on real data and reports: curve per hour, hold-out error vs factory. */
public class Harness {
    public static void main(String[] a) throws Exception {
        List<String> cl = Files.readAllLines(Path.of(a[0]));
        float[] lux = new float[cl.size() - 1], nits = new float[cl.size() - 1];
        for (int i = 1; i < cl.size(); i++) { String[] f = cl.get(i).split(","); lux[i-1] = Float.parseFloat(f[0]); nits[i-1] = Float.parseFloat(f[1]); }
        Curve def = new Curve(lux, nits);
        List<Correction> all = new ArrayList<>();
        ZoneId z = ZoneId.of("Europe/Warsaw");
        for (String l : Files.readAllLines(Path.of(a[1])).subList(1, Files.readAllLines(Path.of(a[1])).size())) {
            String[] f = l.split(",");
            if (!f[4].equals("1")) continue;
            long t = Long.parseLong(f[0]);
            LocalTime lt = Instant.ofEpochMilli(t).atZone(z).toLocalTime();
            all.add(new Correction(t, lt.getHour() * 60 + lt.getMinute(), Float.parseFloat(f[1]), Float.parseFloat(f[2])));
        }
        Params p = new Params();
        if (a.length > 2) for (String kv : a[2].split(";")) { String[] x = kv.split("="); Params.class.getField(x[0]).setDouble(p, Double.parseDouble(x[1])); }
        long now = all.get(all.size() - 1).timeMs + 60000;
        Model m = Learner.fit(def, all, now, p);
        System.out.printf("used %d of %d, outliers %d%n", m.used.size(), all.size(), m.outliers());
        System.out.print("hour offsets (factor): ");
        for (int h = 0; h < 24; h++) System.out.printf("%d:%.2f ", h, Math.exp(m.hourOffset[h]));
        System.out.println();
        int[] hours = {8, 15, 21};
        System.out.printf("%8s %8s", "lux", "factory");
        for (int h : hours) System.out.printf(" %7s", h + ":00");
        System.out.println();
        for (int k = 0; k < def.lux.length; k += (def.lux[k] < 100 ? 1 : 4)) {
            System.out.printf("%8.0f %8.1f", def.lux[k], def.nits[k]);
            for (int h : hours) System.out.printf(" %7.1f", m.curveForHour(h).nits[k]);
            System.out.println();
        }
        // rolling hold-out: train on everything before day d, test on day d (last 14 days)
        double errF = 0, errM = 0, errL = 0, bias = 0; int cnt = 0;
        List<Correction> clean = Learner.clean(all, now, p);
        long day = 86400000L;
        for (Correction c : clean) {
            if (c.timeMs < now - 14 * day) continue;
            List<Correction> train = new ArrayList<>();
            for (Correction x : all) if (x.timeMs < c.timeMs - 3600000) train.add(x);
            Model mt = Learner.fit(def, train, c.timeMs, p);
            double t = Math.log(c.nits);
            double eF = Math.abs(t - Math.log(def.nitsAt(c.lux)));
            double eM = Math.abs(t - Math.log(Math.max(mt.curveForHour(c.minuteOfDay / 60) .nitsAt(c.lux), 2.842)));
            errF += eF; errM += eM; bias += Math.log(Math.max(mt.curveForHour(c.minuteOfDay / 60).nitsAt(c.lux), 2.842)) - t; cnt++;
        }
        System.out.printf("hold-out last 14 days (%d corrections): mean |ln error| factory %.2f (x%.1f), learned %.2f (x%.2f), bias x%.2f%n",
            cnt, errF / cnt, Math.exp(errF / cnt), errM / cnt, Math.exp(errM / cnt), Math.exp(bias / cnt));
    }
}
