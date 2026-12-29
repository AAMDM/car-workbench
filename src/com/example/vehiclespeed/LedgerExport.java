package com.example.vehiclespeed;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * C4：从现有 TripStore / EnergyStore 导出 CSV 账本（Android 适配层）。
 * 零新采集、零权限、零网络；输出目录限定在 getExternalFilesDir 下，
 * 以 canonical path 校验防路径穿越（AGENTS.md 安全纪律）。
 */
public final class LedgerExport {

    private static final String DIR_NAME = "car_workbench_exports";
    private static final SimpleDateFormat FMT =
            new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);

    private LedgerExport() {
    }

    private static String time(long wall) {
        return wall > 0 ? FMT.format(new Date(wall)) : "";
    }

    /** 导出行程账本，返回导出文件的绝对路径 */
    public static String exportTripsCsv(Context c) throws Exception {
        List<TripEngine.Trip> trips = TripStore.loadTrips(c);
        List<String[]> rows = new ArrayList<>();
        for (TripEngine.Trip t : trips) {
            if (t == null) {
                continue;
            }
            rows.add(new String[]{
                    time(t.startWall), time(t.endWall),
                    LedgerExporter.fmt(t.durationMs / 60000.0, 2),
                    LedgerExporter.fmt(t.distanceKm, 3),
                    LedgerExporter.fmt(t.avgSpeedKmh, 1),
                    LedgerExporter.fmt(t.maxSpeedKmh, 1),
                    LedgerExporter.fmt(t.socStart, 1),
                    LedgerExporter.fmt(t.socEnd, 1),
                    LedgerExporter.fmt(t.energyKwh, 3),
                    LedgerExporter.fmt(t.kwhPer100km, 2),
                    nullToEmpty(t.energySource),
                    LedgerExporter.fmt(t.fuelLPer100km, 2),
                    nullToEmpty(t.fuelSource),
                    nullToEmpty(t.distanceSource),
                    nullToEmpty(t.endReason)
            });
        }
        String csv = LedgerExporter.toCsv(LedgerExporter.TRIP_HEADER, rows);
        return write(c, "trips_" + stamp() + ".csv", csv);
    }

    /** 导出能量异常事件账本，返回导出文件的绝对路径 */
    public static String exportEnergyCsv(Context c) throws Exception {
        List<EnergyGuard.Event> events = EnergyStore.load(c);
        List<String[]> rows = new ArrayList<>();
        for (EnergyGuard.Event e : events) {
            if (e == null) {
                continue;
            }
            rows.add(new String[]{
                    time(e.wall),
                    nullToEmpty(e.type),
                    nullToEmpty(e.label),
                    nullToEmpty(e.context),
                    LedgerExporter.fmt(e.socFrom, 1),
                    LedgerExporter.fmt(e.socTo, 1),
                    LedgerExporter.fmt(e.deltaPct, 2),
                    LedgerExporter.fmt(e.windowMs / 1000.0, 1),
                    LedgerExporter.fmt(e.ratePctPerSec, 3),
                    Integer.toString(e.chargeStateRaw),
                    Boolean.toString(e.chargeStateConflict),
                    nullToEmpty(e.brief())
            });
        }
        String csv = LedgerExporter.toCsv(LedgerExporter.ENERGY_HEADER, rows);
        return write(c, "energy_" + stamp() + ".csv", csv);
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    private static String stamp() {
        return FMT.format(new Date()).replace(' ', '_').replace(':', '-');
    }

    /** 安全写文件：目标必须在 base 的 canonical 子路径内 */
    static File outFile(Context c, String name) throws Exception {
        File ext = c.getExternalFilesDir(null);
        if (ext == null) {
            throw new java.io.IOException("外部存储不可用");
        }
        File base = new File(ext, DIR_NAME);
        if (!base.exists() && !base.mkdirs()) {
            throw new java.io.IOException("无法创建导出目录: " + base.getAbsolutePath());
        }
        String canonBase = base.getCanonicalPath();
        File out = new File(base, name).getCanonicalFile();
        if (!out.getPath().startsWith(canonBase + File.separator)) {
            throw new java.io.SecurityException("导出路径越界: " + name);
        }
        return out;
    }

    private static String write(Context c, String name, String content) throws Exception {
        File out = outFile(c, name);
        try (FileOutputStream fos = new FileOutputStream(out, false)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
        }
        return out.getAbsolutePath();
    }
}
