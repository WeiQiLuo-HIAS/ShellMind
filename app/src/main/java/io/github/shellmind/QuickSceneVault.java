package io.github.shellmind;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 一键场景快捷指令库（QuickSceneVault）：
 * 1. 持久化至 {@link SharedPreferences}，首次读取自动预置 6 条高频自然语言模板；
 * 2. 提供完整增删改查（CRUD）、拖拽/指定 ID 排序、恢复默认模板与严格 JSON 校验导入导出；
 * 3. 零外部依赖、纯静态线程安全 API，便于在助理首页、百宝箱与快捷弹窗中复用。
 */
public final class QuickSceneVault {

    public static final String PREFS_NAME = "shellmind_quick_scenes";
    public static final String KEY_SCENES_JSON = "quick_scenes_v1";
    public static final int MAX_SCENES = 24;
    public static final int MAX_TITLE_CHARS = 32;
    public static final int MAX_PROMPT_CHARS = 400;

    private static final AtomicInteger ID_SEQ = new AtomicInteger(1);

    public static final class SceneCard {
        public final String id;
        public final String title;
        public final String prompt;
        public final String category;
        public final String actionHint;
        public final int sortOrder;
        public final boolean builtIn;
        public final long updatedAt;

        public SceneCard(
                String id,
                String title,
                String prompt,
                String category,
                String actionHint,
                int sortOrder,
                boolean builtIn,
                long updatedAt
        ) {
            this.id = safe(id);
            this.title = safe(title);
            this.prompt = safe(prompt);
            this.category = safe(category).isEmpty() ? "自定义" : safe(category);
            this.actionHint = safe(actionHint).isEmpty() ? "chat" : safe(actionHint);
            this.sortOrder = Math.max(0, sortOrder);
            this.builtIn = builtIn;
            this.updatedAt = Math.max(0L, updatedAt);
        }

        public SceneCard withSortOrder(int newOrder) {
            return new SceneCard(id, title, prompt, category, actionHint, newOrder, builtIn, updatedAt);
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("id", id);
                obj.put("title", title);
                obj.put("prompt", prompt);
                obj.put("category", category);
                obj.put("actionHint", actionHint);
                obj.put("sortOrder", sortOrder);
                obj.put("builtIn", builtIn);
                obj.put("updatedAt", updatedAt);
            } catch (Throwable ignored) {}
            return obj;
        }

        public static SceneCard fromJson(JSONObject obj, int fallbackOrder) {
            if (obj == null) return null;
            String id = safe(obj.optString("id", ""));
            String title = safe(obj.optString("title", ""));
            String prompt = safe(obj.optString("prompt", ""));
            if (id.isEmpty() || title.isEmpty() || prompt.isEmpty()) {
                return null;
            }
            if (title.length() > MAX_TITLE_CHARS || prompt.length() > MAX_PROMPT_CHARS) {
                return null;
            }
            String category = safe(obj.optString("category", "自定义"));
            String actionHint = safe(obj.optString("actionHint", "chat"));
            int order = obj.has("sortOrder") ? obj.optInt("sortOrder", fallbackOrder) : fallbackOrder;
            boolean builtIn = obj.optBoolean("builtIn", false);
            long updatedAt = obj.optLong("updatedAt", 0L);
            return new SceneCard(id, title, prompt, category, actionHint, order, builtIn, updatedAt);
        }
    }

    public static final class ValidationResult {
        public final boolean ok;
        public final String error;
        public final List<SceneCard> scenes;

        public ValidationResult(boolean ok, String error, List<SceneCard> scenes) {
            this.ok = ok;
            this.error = safe(error);
            this.scenes = scenes != null
                    ? Collections.unmodifiableList(new ArrayList<>(scenes))
                    : Collections.emptyList();
        }
    }

    private QuickSceneVault() {}

    public static List<SceneCard> buildDefaultScenes() {
        long now = System.currentTimeMillis();
        List<SceneCard> defaults = new ArrayList<>(6);
        defaults.add(new SceneCard(
                "preset_morning_brief",
                "早间通知与进度简报",
                "帮我汇总今天早上手机里的未读重要通知、待办安排和电脑端最新进度，按紧急程度列成简报。",
                "日常简报",
                "chat",
                0,
                true,
                now
        ));
        defaults.add(new SceneCard(
                "preset_photo_solve",
                "拍图解题翻译",
                "帮我拍张图或读我选中的图片，先提取里面的文字并翻译，再分步解答重点问题。",
                "视觉识图",
                "camera_vision",
                1,
                true,
                now
        ));
        defaults.add(new SceneCard(
                "preset_polish_clipboard",
                "润色我剪贴板的文字",
                "请读取我剪贴板里的文字，按自然流畅的中文润色一版，保留原意并给我直接可复制的成品。",
                "文字处理",
                "clipboard_polish",
                2,
                true,
                now
        ));
        defaults.add(new SceneCard(
                "preset_add_todo",
                "帮我记条待办",
                "帮我记一条临时待办到随身备忘里，先问我要记什么事项和大概截止时间。",
                "随手记事",
                "pocket_note",
                3,
                true,
                now
        ));
        defaults.add(new SceneCard(
                "preset_pickup_schedule",
                "查看今天取件码与行程",
                "帮我查看随身备忘和通知里今天所有的快递取件码、车次航班或日程安排，按时间整理出来。",
                "出行取件",
                "pocket_query",
                4,
                true,
                now
        ));
        defaults.add(new SceneCard(
                "preset_desktop_progress",
                "查电脑最新进展",
                "帮我查一下已配对电脑上最近的工作进展和未读汇报，用几句话告诉我最需要关注的结果。",
                "电脑联动",
                "desktop_status",
                5,
                true,
                now
        ));
        return Collections.unmodifiableList(defaults);
    }

    public static synchronized List<SceneCard> listScenes(Context ctx) {
        if (ctx == null) return buildDefaultScenes();
        SharedPreferences sp = prefs(ctx);
        if (sp == null) return buildDefaultScenes();

        String raw = sp.getString(KEY_SCENES_JSON, "");
        if (raw == null || raw.trim().isEmpty()) {
            List<SceneCard> defaults = new ArrayList<>(buildDefaultScenes());
            persistQuietly(sp, defaults);
            return Collections.unmodifiableList(defaults);
        }
        ValidationResult parsed = validateSceneJson(raw);
        if (!parsed.ok || parsed.scenes.isEmpty()) {
            List<SceneCard> defaults = new ArrayList<>(buildDefaultScenes());
            persistQuietly(sp, defaults);
            return Collections.unmodifiableList(defaults);
        }
        return parsed.scenes;
    }

    public static synchronized SceneCard getSceneById(Context ctx, String id) {
        String target = safe(id);
        if (target.isEmpty()) return null;
        for (SceneCard card : listScenes(ctx)) {
            if (target.equals(card.id)) {
                return card;
            }
        }
        return null;
    }

    public static synchronized SceneCard addScene(
            Context ctx,
            String title,
            String prompt,
            String category,
            String actionHint
    ) {
        String cleanTitle = safe(title);
        String cleanPrompt = safe(prompt);
        if (cleanTitle.isEmpty() || cleanPrompt.isEmpty()) {
            throw new IllegalArgumentException("快捷指令标题和内容不能为空");
        }
        if (cleanTitle.length() > MAX_TITLE_CHARS) {
            throw new IllegalArgumentException("标题最多 " + MAX_TITLE_CHARS + " 个字");
        }
        if (cleanPrompt.length() > MAX_PROMPT_CHARS) {
            throw new IllegalArgumentException("指令内容最多 " + MAX_PROMPT_CHARS + " 个字");
        }

        List<SceneCard> current = new ArrayList<>(listScenes(ctx));
        if (current.size() >= MAX_SCENES) {
            throw new IllegalStateException("最多可保存 " + MAX_SCENES + " 条快捷指令");
        }
        String newId = "scene_" + System.currentTimeMillis() + "_" + ID_SEQ.getAndIncrement();
        SceneCard created = new SceneCard(
                newId,
                cleanTitle,
                cleanPrompt,
                category,
                actionHint,
                current.size(),
                false,
                System.currentTimeMillis()
        );
        current.add(created);
        persistNormalized(ctx, current);
        return created;
    }

    public static synchronized SceneCard updateScene(
            Context ctx,
            String id,
            String newTitle,
            String newPrompt,
            String newCategory,
            String newActionHint
    ) {
        String targetId = safe(id);
        if (targetId.isEmpty()) return null;
        String cleanTitle = safe(newTitle);
        String cleanPrompt = safe(newPrompt);
        if (cleanTitle.isEmpty() || cleanPrompt.isEmpty()) {
            throw new IllegalArgumentException("快捷指令标题和内容不能为空");
        }
        if (cleanTitle.length() > MAX_TITLE_CHARS || cleanPrompt.length() > MAX_PROMPT_CHARS) {
            throw new IllegalArgumentException("标题或指令内容超出字数限制");
        }

        List<SceneCard> current = new ArrayList<>(listScenes(ctx));
        for (int i = 0; i < current.size(); i++) {
            SceneCard old = current.get(i);
            if (targetId.equals(old.id)) {
                SceneCard updated = new SceneCard(
                        old.id,
                        cleanTitle,
                        cleanPrompt,
                        safe(newCategory).isEmpty() ? old.category : newCategory,
                        safe(newActionHint).isEmpty() ? old.actionHint : newActionHint,
                        i,
                        old.builtIn,
                        System.currentTimeMillis()
                );
                current.set(i, updated);
                persistNormalized(ctx, current);
                return updated;
            }
        }
        return null;
    }

    public static synchronized boolean deleteScene(Context ctx, String id) {
        String targetId = safe(id);
        if (targetId.isEmpty()) return false;
        List<SceneCard> current = new ArrayList<>(listScenes(ctx));
        int removedIdx = -1;
        for (int i = 0; i < current.size(); i++) {
            if (targetId.equals(current.get(i).id)) {
                removedIdx = i;
                break;
            }
        }
        if (removedIdx < 0) return false;
        current.remove(removedIdx);
        persistNormalized(ctx, current);
        return true;
    }

    public static synchronized boolean moveScene(Context ctx, int fromIndex, int toIndex) {
        List<SceneCard> current = new ArrayList<>(listScenes(ctx));
        if (fromIndex < 0 || fromIndex >= current.size() || toIndex < 0 || toIndex >= current.size()) {
            return false;
        }
        if (fromIndex == toIndex) return true;
        SceneCard item = current.remove(fromIndex);
        current.add(toIndex, item);
        persistNormalized(ctx, current);
        return true;
    }

    public static synchronized boolean reorderByIds(Context ctx, List<String> orderedIds) {
        if (orderedIds == null || orderedIds.isEmpty()) return false;
        List<SceneCard> current = new ArrayList<>(listScenes(ctx));
        Map<String, SceneCard> byId = new LinkedHashMap<>();
        for (SceneCard c : current) {
            byId.put(c.id, c);
        }
        List<SceneCard> reordered = new ArrayList<>(current.size());
        Set<String> placed = new LinkedHashSet<>();
        for (String rawId : orderedIds) {
            String key = safe(rawId);
            if (key.isEmpty() || !byId.containsKey(key) || !placed.add(key)) continue;
            reordered.add(byId.get(key));
        }
        if (reordered.isEmpty()) return false;
        for (SceneCard c : current) {
            if (placed.add(c.id)) {
                reordered.add(c);
            }
        }
        persistNormalized(ctx, reordered);
        return true;
    }

    public static synchronized List<SceneCard> resetToDefaults(Context ctx) {
        List<SceneCard> defaults = new ArrayList<>(buildDefaultScenes());
        persistNormalized(ctx, defaults);
        return Collections.unmodifiableList(defaults);
    }

    public static synchronized String exportToJson(Context ctx) {
        return serializeScenes(listScenes(ctx));
    }

    public static synchronized ValidationResult importFromJson(Context ctx, String rawJson) {
        ValidationResult res = validateSceneJson(rawJson);
        if (!res.ok) return res;
        persistNormalized(ctx, new ArrayList<>(res.scenes));
        return res;
    }

    /**
     * 严格 JSON 校验：验证数组语法、非空、字段类型、字数边界与 ID 唯一性，并按 sortOrder 归一化排序。
     */
    public static ValidationResult validateSceneJson(String rawJson) {
        if (rawJson == null || rawJson.trim().isEmpty()) {
            return new ValidationResult(false, "快捷指令 JSON 为空", Collections.emptyList());
        }
        final JSONArray arr;
        try {
            arr = new JSONArray(rawJson.trim());
        } catch (Throwable err) {
            return new ValidationResult(false, "JSON 格式不正确，请检查括号与引号", Collections.emptyList());
        }
        if (arr.length() == 0) {
            return new ValidationResult(false, "至少需要保留 1 条快捷指令", Collections.emptyList());
        }
        if (arr.length() > MAX_SCENES) {
            return new ValidationResult(false, "快捷指令数量超出上限（最多 " + MAX_SCENES + " 条）", Collections.emptyList());
        }

        List<SceneCard> parsed = new ArrayList<>(arr.length());
        Set<String> seenIds = new LinkedHashSet<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) {
                return new ValidationResult(false, "第 " + (i + 1) + " 条不是合法的对象结构", Collections.emptyList());
            }
            String id = safe(obj.optString("id", ""));
            String title = safe(obj.optString("title", ""));
            String prompt = safe(obj.optString("prompt", ""));
            if (id.isEmpty()) {
                return new ValidationResult(false, "第 " + (i + 1) + " 条缺少 id", Collections.emptyList());
            }
            if (!seenIds.add(id)) {
                return new ValidationResult(false, "存在重复的快捷指令 id：" + id, Collections.emptyList());
            }
            if (title.isEmpty() || title.length() > MAX_TITLE_CHARS) {
                return new ValidationResult(false, "第 " + (i + 1) + " 条标题为空或超过 " + MAX_TITLE_CHARS + " 字", Collections.emptyList());
            }
            if (prompt.isEmpty() || prompt.length() > MAX_PROMPT_CHARS) {
                return new ValidationResult(false, "第 " + (i + 1) + " 条指令内容为空或超过 " + MAX_PROMPT_CHARS + " 字", Collections.emptyList());
            }
            SceneCard card = SceneCard.fromJson(obj, i);
            if (card == null) {
                return new ValidationResult(false, "第 " + (i + 1) + " 条字段校验失败", Collections.emptyList());
            }
            parsed.add(card);
        }

        parsed.sort(Comparator.comparingInt(c -> c.sortOrder));
        List<SceneCard> normalized = new ArrayList<>(parsed.size());
        for (int i = 0; i < parsed.size(); i++) {
            normalized.add(parsed.get(i).withSortOrder(i));
        }
        return new ValidationResult(true, "", normalized);
    }

    private static void persistNormalized(Context ctx, List<SceneCard> list) {
        if (ctx == null) return;
        SharedPreferences sp = prefs(ctx);
        if (sp == null) return;
        List<SceneCard> normalized = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            normalized.add(list.get(i).withSortOrder(i));
        }
        persistQuietly(sp, normalized);
    }

    private static void persistQuietly(SharedPreferences sp, List<SceneCard> scenes) {
        if (sp == null) return;
        sp.edit().putString(KEY_SCENES_JSON, serializeScenes(scenes)).apply();
    }

    private static String serializeScenes(List<SceneCard> scenes) {
        JSONArray arr = new JSONArray();
        if (scenes != null) {
            for (int i = 0; i < scenes.size(); i++) {
                arr.put(scenes.get(i).withSortOrder(i).toJson());
            }
        }
        return arr.toString();
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }
}
