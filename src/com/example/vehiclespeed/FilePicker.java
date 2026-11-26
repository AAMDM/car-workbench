package com.example.vehiclespeed;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;

import java.util.Collections;
import java.util.Locale;

/**
 * v1.41 内置音频文件浏览器：从 /storage/emulated/0 逐层进入，点选音频文件回填路径。
 * 为什么不用系统 SAF（ACTION_OPEN_DOCUMENT）：
 * 1) 它返回 content:// URI，与本应用的「文件完整路径」规则语义不匹配（引擎/日志都难读）；
 * 2) URI 授权需持久化、文件迁移后失效，排查麻烦。
 * 直接 File 遍历 + 已申请的 READ_EXTERNAL_STORAGE 权限即可，所见即所得。
 * 车机竖屏大屏：列表行高加大、单列，适合驾驶环境点按。
 */
final class FilePicker {

    private FilePicker() {
    }

    /** 音频扩展名（小写比较） */
    private static final String[] AUDIO_EXT = {
            ".mp3", ".m4a", ".wav", ".ogg", ".flac", ".aac", ".opus", ".wma"
    };

    /** 浏览起始目录 */
    private static final File START_DIR = new File("/storage/emulated/0");

    /** 弹出浏览器；选中音频文件后 setText 回填 target */
    static void pick(Activity act, EditText target) {
        show(act, START_DIR, target);
    }

    private static void show(final Activity act, final File dir, final EditText target) {
        if (act.isFinishing()) return;

        final ArrayList<File> entries = new ArrayList<>();
        final ArrayList<String> rows = new ArrayList<>();
        File parent = dir.getParentFile();
        boolean canUp = parent != null && parent.exists();

        if (canUp) {
            rows.add("⬆ 上级（" + parent.getAbsolutePath() + "）");
        }
        File[] files = dir.listFiles();
        if (files == null) {
            rows.add("（目录不可读：检查存储权限）");
        } else {
            ArrayList<File> dirs = new ArrayList<>();
            ArrayList<File> auds = new ArrayList<>();
            for (File f : files) {
                if (f.isDirectory()) {
                    dirs.add(f);
                } else if (isAudio(f.getName())) {
                    auds.add(f);
                }
            }
            Collections.sort(dirs);
            Collections.sort(auds);
            entries.addAll(dirs);
            entries.addAll(auds);
            for (File d : dirs) {
                rows.add("📁 " + d.getName());
            }
            for (File a : auds) {
                rows.add("🎵 " + a.getName());
            }
            if (dirs.isEmpty() && auds.isEmpty()) {
                rows.add("（无子目录、无音频文件）");
            }
        }

        final ArrayAdapter<String> ad = new ArrayAdapter<>(act,
                android.R.layout.simple_list_item_1, rows) {
            @Override
            public android.view.View getView(int position, android.view.View convertView,
                                             ViewGroup parent) {
                android.view.View v = super.getView(position, convertView, parent);
                // 车机大屏：加大行高，便于点按
                v.setPadding(v.getPaddingLeft() + 8,
                        v.getPaddingTop() + 14,
                        v.getPaddingRight() + 8,
                        v.getPaddingBottom() + 14);
                return v;
            }
        };

        ListView lv = new ListView(act);
        lv.setAdapter(ad);

        AlertDialog dlg = new AlertDialog.Builder(act)
                .setTitle("选择音频：" + dir.getAbsolutePath())
                .setView(lv)
                .setNegativeButton("取消", null)
                .create();

        lv.setOnItemClickListener((p, v, pos, id) -> {
            if (canUp && pos == 0) {
                show(act, parent, target);
                dlg.dismiss();
                return;
            }
            int idx = canUp ? pos - 1 : pos;
            if (idx < 0 || idx >= entries.size()) {
                return; // 提示行
            }
            File f = entries.get(idx);
            if (f.isDirectory()) {
                dlg.dismiss();
                show(act, f, target);
            } else {
                target.setText(f.getAbsolutePath());
                Toast.makeText(act, "已选择: " + f.getName(), Toast.LENGTH_SHORT).show();
                dlg.dismiss();
            }
        });

        dlg.show();
        // 车机宽屏：列表对话框拉宽
        try {
            android.view.Window w = dlg.getWindow();
            if (w != null) {
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                        (int) (act.getResources().getDisplayMetrics().heightPixels * 0.8));
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isAudio(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        for (String ext : AUDIO_EXT) {
            if (n.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }
}
