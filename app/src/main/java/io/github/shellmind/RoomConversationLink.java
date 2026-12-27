package io.github.shellmind;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.json.JSONObject;

/** Exact, read-only room member lookup. Group content never supplies native session details. */
final class RoomConversationLink {
    final RemoteCodexChat.Target target;
    final boolean projectOnly;
    final boolean differentWorkspace;

    private RoomConversationLink(RemoteCodexChat.Target target, boolean projectOnly, boolean differentWorkspace) {
        this.target = target;
        this.projectOnly = projectOnly;
        this.differentWorkspace = differentWorkspace;
    }

    private static void verify(boolean ok) {
        if (!ok) throw new IllegalStateException("群成员或会话信息已变化，请刷新后重试。");
    }

    private static String value(JSONObject obj, String key) {
        Object raw = obj == null ? null : obj.opt(key);
        return raw instanceof String ? (String)raw : "";
    }

    static boolean validMember(String id) {
        return id != null && id.matches("p-[0-9a-f]{22}");
    }

    static JSONObject request(String room, String id, String msg) throws Exception {
        verify(room != null && !room.trim().isEmpty() && validMember(id));
        verify(msg != null && msg.matches("[A-Za-z0-9_.:-]{1,120}"));
        return new JSONObject().put("action", "conversation").put("workspaceDir", room)
                .put("participantId", id).put("messageId", msg);
    }

    static String memberId(String host, String session) throws Exception {
        boolean nativeId = session != null && session.matches(
                "(?i)[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}");
        boolean localId = session != null && session.matches("[A-Za-z0-9_.:@-]{1,120}");
        verify("dsh".equals(host) ? localId : ("codex".equals(host) || "antigravity".equals(host)) && nativeId);
        verify(!session.startsWith("ws:") && !session.startsWith("strm_"));
        // Same ASCII tuple as keyOf() in project-room-feed, independent of translated names.
        byte[] bytes = ("[\"" + host + "\",\"" + session + "\"]").getBytes(StandardCharsets.UTF_8);
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(bytes);
        char[] alphabet = "0123456789abcdef".toCharArray();
        StringBuilder label = new StringBuilder("p-");
        for (int i=0; i<11; i++) label.append(alphabet[(hash[i] & 255) >> 4]).append(alphabet[hash[i] & 15]);
        return label.toString();
    }

    static RoomConversationLink read(JSONObject data, String room, String id, String msg) throws Exception {
        verify(data != null && Boolean.TRUE.equals(data.opt("ok")) && validMember(id) && room != null && msg != null
                && !msg.isEmpty() && room.equals(value(data, "workspaceDir")) && id.equals(value(data, "participantId"))
                && msg.equals(value(data, "messageId")));
        JSONObject row = data.optJSONObject("conversation");
        verify(row != null);
        String host = value(row, "hostId"), session = value(row, "sessionId");
        String dir = value(row, "workspaceDir"), source = value(data, "source");
        verify(id.equals(memberId(host,session)) && ("session".equals(source) ||
                ("project".equals(source) && "antigravity".equals(host))));
        verify(dir.length() <= 400 && dir.equals(dir.trim()) && !dir.contains("\n") && !dir.contains("\r")
                && dir.indexOf('\0') < 0 && (dir.startsWith("/") || dir.startsWith("\\\\") || dir.matches("[A-Za-z]:[\\\\/].*")));
        for (String s : dir.replace('\\','/').split("/")) verify(!"..".equals(s));
        String title = value(row, "title");
        if (title.length() > 120 || title.contains("\r") || title.contains("\n")) title = "";
        RemoteCodexChat.Target target = new RemoteCodexChat.Target(host, session, dir, title);
        verify(target.ready());
        boolean isCustomGroup = room.startsWith("group-");
        String normDir = dir.replace('\\', '/').replaceAll("/+$", "");
        String normRoom = room.replace('\\', '/').replaceAll("/+$", "");
        boolean other = !"@all".equals(room) && !isCustomGroup
                && (!normDir.equalsIgnoreCase(normRoom) || Boolean.TRUE.equals(data.opt("otherWorkspace")));
        return new RoomConversationLink(target,"project".equals(source),other);
    }
}
