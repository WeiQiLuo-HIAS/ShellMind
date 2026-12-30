package io.github.shellmind;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;

import static io.github.shellmind.RemoteCodexChat.Target;

/** Immutable copies in private cache, scoped to one original conversation. */
final class ConversationMaterials {
    static final int CHUNK=262144, FILES=8, BINARY=8388608, TOTAL=12582912, TEXT=400000, CHARS=100000;
    static final String DEFAULT_TEXT="请查看这次附上的文件";
    static final String PATH="/api/exoskeleton/mobile/material";
    static void check(boolean valid,String message) {
        if (!valid) throw new IllegalStateException(message);
    }
    private static String hex(byte[] bytes) {
        StringBuilder out=new StringBuilder(2*bytes.length);
        final String alphabet="0123456789abcdef";
        for(byte b:bytes)out.append(alphabet.charAt((b&255)>>>4)).append(alphabet.charAt(b&15));
        return out.toString();
    }
    static String type(String name,String hint) {
        check(name!=null && !name.isEmpty() && name.length()<=140 && name.equals(name.trim())
                && !name.startsWith(".") && !name.matches("(?s).*[\\\\/:*?\"<>|\\x00-\\x1f\\x7f].*"),
                "文件名含路径、特殊字符或超过 140 字，请改名后再选。");
        String n=name.toLowerCase(Locale.ROOT);
        String mime;
        if(n.endsWith(".png"))mime="image/png";
        else if(n.endsWith(".jpeg") || n.endsWith(".jpg"))mime="image/jpeg";
        else if(n.endsWith(".webp"))mime="image/webp";
        else if(n.endsWith(".pdf"))mime="application/pdf";
        else if(n.endsWith(".md"))mime="text/markdown";
        else if(n.endsWith(".csv"))mime="text/csv";
        else if(n.endsWith(".json"))mime="application/json";
        else if(n.matches(".*\\.(txt|log|js|ts|py|yml|yaml|css|html)$"))mime="text/plain";
        else throw new IllegalStateException("支持 PNG、JPEG、WebP、PDF 和 UTF-8 文本，请核对扩展名。");
        String given=hint==null ? "" : hint.split(";",2)[0].trim().toLowerCase(Locale.ROOT);
        boolean text=mime.startsWith("text/") || "application/json".equals(mime);
        check(given.isEmpty() || "application/octet-stream".equals(given) || "*/*".equals(given)
                || given.equals(mime) || text && (given.startsWith("text/") || given.equals("application/javascript")
                || given.equals("application/yaml")) || "image/jpeg".equals(mime) && "image/jpg".equals(given),
                "扩展名与文件类型不一致，请重新选择。");
        return mime;
    }
    private static byte[] readAt(RandomAccessFile in,long pos,int length) throws Exception {
        byte[] part=new byte[length];in.seek(pos);in.readFully(part);return part;
    }
    private static int validate(File f,String mime,int n) throws Exception {
        try (RandomAccessFile in=new RandomAccessFile(f,"r")) {
            if(mime.startsWith("text/") || "application/json".equals(mime)) {
                String s;
                try {s=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(readAt(in,0,n))).toString();}
                catch(CharacterCodingException bad){throw new IllegalStateException("文本文件必须使用完整的 UTF-8 编码。");}
                if(s.startsWith("\ufeff"))s=s.substring(1);
                check(!s.trim().isEmpty() && s.indexOf('\0')<0,"文本为空或包含无效控制字节。");
                check(s.length()<=CHARS,"文本合计最多 100000 字符，请减少内容后重选。");
                return s.length();
            }
            byte[] head=readAt(in,0,Math.min(n,16));
            String marker=new String(head,StandardCharsets.ISO_8859_1);
            boolean valid;
            switch(mime) {
                case "image/png":
                    valid=n>=45 && hex(head).startsWith("89504e470d0a1a0a") && marker.endsWith("IHDR")
                            && "49454e44ae426082".equals(hex(readAt(in,n-8,8)));break;
                case "image/jpeg":
                    valid=n>=16 && hex(head).startsWith("ffd8ff") && "ffd9".equals(hex(readAt(in,n-2,2)));break;
                case "image/webp":
                    valid=n>=20 && marker.startsWith("RIFF") && marker.startsWith("WEBP",8)
                            && ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN).getInt(4)==n-8;break;
                default:
                    int len=Math.min(2048,n);
                    valid=marker.matches("(?s)%PDF-\\d\\.\\d.*")
                            && new String(readAt(in,n-len,len),StandardCharsets.ISO_8859_1).matches("(?s).*%%EOF\\s*");
            }
            check(valid,"图片或 PDF 的头尾不完整，或与文件类型不符。");
            return 0;
        }
    }

    static final class Item {
        final String name,mime,sha256;
        final int size,chars;
        final File file;
        private Item(File file,String name,String mime,String hash,int size,int chars) {
            this.file=file; this.name=name; this.mime=mime; this.sha256=hash; this.size=size; this.chars=chars;
        }
        static Item copy(File root,String name,String hint,InputStream src) throws Exception {
            return copy(root,name,hint,src,TOTAL);
        }
        static Item copy(File root,String name,String hint,InputStream src,int remaining) throws Exception {
            String mime=type(name,hint);
            boolean text=mime.startsWith("text/") || "application/json".equals(mime);
            check(src!=null,"无法读取所选文件，请重新选择。");
            File temp=File.createTempFile("material-", ".part",root);
            boolean ready=false;
            try {
                MessageDigest md=MessageDigest.getInstance("SHA-256");
                int size=0;
                try(FileOutputStream out=new FileOutputStream(temp)) {
                    byte[] buffer=new byte[32768];
                    int n;
                    while((n=src.read(buffer))!=-1) {
                        check(n>0,"文件读取中断，请重新选择。");
                        size+=n;
                        check(size<=(text ? TEXT : BINARY),text ? "每份文本最多 400000 字节。" : "每份图片或 PDF 最多 8 MiB。");
                        check(size<=remaining,"所有资料合计最多 12 MiB。");
                        md.update(buffer,0,n);out.write(buffer,0,n);
                    }
                }
                check(size>0,"文件为空，请重新选择。");
                int count=validate(temp,mime,size);
                Item item=new Item(temp,name,mime,hex(md.digest()),size,count);
                ready=true;return item;
            } finally { if(!ready)temp.delete(); }
        }
        void verify() throws Exception {
            final String error="本机暂存文件已丢失或发生变化，请移除后重新选择。";
            check(file.isFile() && file.length()==size,error);
            MessageDigest md=MessageDigest.getInstance("SHA-256");
            try(FileInputStream in=new FileInputStream(file)) {
                byte[] block=new byte[32768];int n;
                while((n=in.read(block))!=-1)md.update(block,0,n);
            }
            check(hex(md.digest()).equals(sha256),error);
        }
        JSONObject metadata(int slot) throws Exception {
            return new JSONObject().put("slot",slot).put("name",name).put("mimeType",mime)
                    .put("sha256",sha256).put("size",size);
        }
        boolean isImage() {
            return mime != null && mime.startsWith("image/");
        }
        String kind() {
            return RemoteCodexChat.Attachment.inferKind("", mime, name);
        }
        String badgeLabel() {
            return RemoteCodexChat.Attachment.badgeFor(kind(), mime, name);
        }
        RemoteCodexChat.Attachment toPreviewAttachment() {
            return new RemoteCodexChat.Attachment(
                    name,
                    kind(),
                    mime,
                    size,
                    "",
                    sha256,
                    file != null ? file.getAbsolutePath() : ""
            );
        }
        void remove(){file.delete();}
    }
    static final class RestorableFile {
        final File file;
        final String name;
        final String mimeType;
        final String kind;

        RestorableFile(File file, String name, String mimeType, String kind) {
            this.file = file;
            this.name = name == null ? "" : name.trim();
            this.mimeType = mimeType == null ? "" : mimeType.trim();
            this.kind = kind == null ? "" : kind.trim();
        }
    }

    private static String detectBinaryMimeByMagic(File file) {
        if (file == null || !file.isFile()) return "";
        long len = file.length();
        if (len < 12L) return "";
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            byte[] head = readAt(in, 0, (int) Math.min(len, 16L));
            String headHex = hex(head);
            String marker = new String(head, StandardCharsets.ISO_8859_1);
            if (len >= 45L && headHex.startsWith("89504e470d0a1a0a") && marker.endsWith("IHDR")) {
                return "image/png";
            }
            if (len >= 16L && headHex.startsWith("ffd8ff")) {
                return "image/jpeg";
            }
            if (len >= 20L && marker.startsWith("RIFF") && marker.startsWith("WEBP", 8)) {
                return "image/webp";
            }
            if (marker.startsWith("%PDF-")) {
                return "application/pdf";
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private static String extensionForDetectedMime(String mime) {
        if ("image/png".equals(mime)) return ".png";
        if ("image/jpeg".equals(mime)) return ".jpg";
        if ("image/webp".equals(mime)) return ".webp";
        if ("application/pdf".equals(mime)) return ".pdf";
        return "";
    }

    private static String sanitizeRestorableName(String rawName, String fallbackFileName) {
        String candidate = rawName == null ? "" : rawName.trim();
        if (candidate.isEmpty() && fallbackFileName != null) {
            candidate = fallbackFileName.trim();
        }
        candidate = candidate.replace('\\', '/');
        int slash = candidate.lastIndexOf('/');
        if (slash >= 0) {
            candidate = candidate.substring(slash + 1);
        }
        candidate = candidate.replaceAll("[\\\\/:*?\"<>|\\x00-\\x1f\\x7f]", "_").trim();
        while (candidate.startsWith(".")) {
            candidate = candidate.substring(1).trim();
        }
        if (candidate.length() > 140) {
            int dot = candidate.lastIndexOf('.');
            String ext = (dot > 0 && candidate.length() - dot <= 10) ? candidate.substring(dot) : "";
            int keep = Math.max(1, 140 - ext.length());
            candidate = candidate.substring(0, keep) + ext;
        }
        return candidate;
    }

    private static String replaceOrAppendExtension(String cleanName, String ext, String fallbackBase) {
        String base = cleanName;
        if (base == null || base.isEmpty()) {
            base = fallbackBase;
        } else {
            int dot = base.lastIndexOf('.');
            if (dot > 0 && base.length() - dot <= 10) {
                base = base.substring(0, dot);
            }
            if (base.isEmpty()) base = fallbackBase;
        }
        int maxBase = Math.max(1, 140 - ext.length());
        if (base.length() > maxBase) {
            base = base.substring(0, maxBase);
        }
        return base + ext;
    }

    private static String[] resolveRestorableNameAndMime(RestorableFile src) {
        String cleanName = sanitizeRestorableName(src.name, src.file != null ? src.file.getName() : "");
        String detectedMime = detectBinaryMimeByMagic(src.file);
        if (!detectedMime.isEmpty()) {
            // 原名与实际魔数完全一致时严格保留原文件名与 MIME
            if (!cleanName.isEmpty()) {
                try {
                    String resolved = type(cleanName, detectedMime);
                    return new String[]{cleanName, resolved};
                } catch (IllegalStateException ignored) {}
            }
            // 本地压缩副本格式与原后缀不同（如 PNG 压缩存成 JPEG）时对齐扩展名，确保重发严格通过校验
            String ext = extensionForDetectedMime(detectedMime);
            String fallbackBase = detectedMime.startsWith("image/") ? "image" : "document";
            String alignedName = replaceOrAppendExtension(cleanName, ext, fallbackBase);
            return new String[]{alignedName, detectedMime};
        }
        String hint = src.mimeType;
        if (!cleanName.isEmpty()) {
            try {
                String resolved = type(cleanName, hint);
                return new String[]{cleanName, resolved};
            } catch (IllegalStateException ignored) {}
        }
        String lowKind = src.kind.toLowerCase(Locale.ROOT);
        if ("text".equals(lowKind) || (hint != null && hint.toLowerCase(Locale.ROOT).startsWith("text/"))) {
            String alignedName = replaceOrAppendExtension(cleanName, ".txt", "note");
            return new String[]{alignedName, "text/plain"};
        }
        return new String[]{cleanName, hint};
    }

    /**
     * 从本机现存副本文件批量拷贝并校验为可发送的 Material Item（可在后台线程安全执行）。
     * 严格保留原文件名、MIME、kind、魔数与大小限制；若全部文件缺失返回空列表。
     */
    static List<Item> copyLocalFilesToItems(
            File cacheRoot,
            List<RestorableFile> sources,
            int existingCount,
            int existingBytes
    ) throws Exception {
        if (sources == null || sources.isEmpty()) {
            return new ArrayList<>();
        }
        check(cacheRoot != null && (cacheRoot.isDirectory() || cacheRoot.mkdirs()), "本机无法暂存，请检查可用空间。");
        int remainingBytes = Math.max(0, TOTAL - Math.max(0, existingBytes));
        int maxAdditional = Math.max(0, FILES - Math.max(0, existingCount));
        List<Item> restored = new ArrayList<>();
        IllegalStateException firstValidationError = null;
        try {
            for (RestorableFile src : sources) {
                if (src == null || src.file == null || !src.file.isFile() || src.file.length() <= 0L) {
                    continue;
                }
                check(restored.size() < maxAdditional, "一次最多 8 份资料。");
                String[] nameAndMime = resolveRestorableNameAndMime(src);
                try (FileInputStream in = new FileInputStream(src.file)) {
                    Item item = Item.copy(cacheRoot, nameAndMime[0], nameAndMime[1], in, remainingBytes);
                    restored.add(item);
                    remainingBytes -= item.size;
                } catch (IllegalStateException validationErr) {
                    if (firstValidationError == null) {
                        firstValidationError = validationErr;
                    }
                }
            }
            if (restored.isEmpty() && firstValidationError != null) {
                throw firstValidationError;
            }
            return restored;
        } catch (Exception err) {
            for (Item item : restored) {
                item.remove();
            }
            throw err;
        }
    }

    static final class Draft {
        private final List<Item> items=new ArrayList<>();
        private Attempt last;
        int count(){return items.size();}
        int bytes(){int total=0; for(Item item:items)total+=item.size;return total;}
        List<Item> items(){return new ArrayList<>(items);}
        int restoreFromLocalFiles(File cacheRoot, List<RestorableFile> sources) throws Exception {
            List<Item> restored = copyLocalFilesToItems(cacheRoot, sources, count(), bytes());
            if (restored.isEmpty()) {
                return 0;
            }
            add(restored);
            return restored.size();
        }
        void add(List<Item> incoming) {
            try {
                check(items.size()+incoming.size()<=FILES,"一次最多 8 份资料。");
                int bytes=bytes(),chars=0;
                for(Item item:items)chars+=item.chars;
                for(Item item:incoming){bytes+=item.size;chars+=item.chars;}
                check(bytes<=TOTAL,"所有资料合计最多 12 MiB。");
                check(chars<=CHARS,"文本合计最多 100000 字符，请减少内容后重选。");
                items.addAll(incoming);last=null;
            } catch(RuntimeException problem) {
                for(Item item:incoming)item.remove();
                throw problem;
            }
        }
        void remove(int index){items.remove(index).remove();last=null;}
        void clear(){for(Item item:items)item.remove();items.clear();last=null;}
        boolean isPostedRequest(String id){return last!=null && last.posted && last.requestId.equals(id);}
        Attempt prepare(Target target,String raw) {return prepare(target,raw,"");}
        Attempt prepare(Target target,String raw,String scope) {
            check(target.ready() && target.session.matches("[a-zA-Z0-9._:@-]{1,120}"),"原会话或项目无法确认，已保留草稿。");
            check(!items.isEmpty(),"请先添加资料。");
            check(raw.length()<=12000,"附资料的说明最多 12000 字，请修改后发送。");
            check(raw.indexOf('\0')<0,"说明中含无效控制字节。");
            String text=raw.trim().isEmpty() ? DEFAULT_TEXT : raw;
            if(last==null || !last.key.equals(target.key()) || !last.text.equals(text))
                last=new Attempt(target,text,items(),scope);
            check(last.scope.equals(scope),"查收方式已变化，已保留资料。请刷新原会话核对。");
            return last;
        }
    }
    interface Sender {JSONObject send(JSONObject chunk) throws Exception;}
    static final class Attempt {
        final String requestId=UUID.randomUUID().toString();
        final String uploadId=UUID.randomUUID().toString();
        final String text,key,scope;
        private final List<Item> files;
        private int slot,offset;
        boolean posted;
        int count(){return files.size();}
        private Attempt(Target target,String text,List<Item> files,String scope) {
            this.scope=scope;
            this.text=text; this.files=files; this.key=target.key();
        }
        private void target(Target t) {check(key.equals(t.key()) && t.ready(),"所选会话已变化，资料仍在原草稿中。");}
        private static boolean number(JSONObject o,String field,int n) {
            Object raw=o.opt(field);
            return raw instanceof Number && ((Number)raw).doubleValue()==n;
        }
        private static boolean same(JSONObject o,String field,String value) {
            return !o.has(field) || value.equals(o.opt(field));
        }
        void upload(Target t,Sender sender,Consumer<String> progress) throws Exception {
            target(t);
            for(Item item:files)item.verify();
            while(slot<files.size()) {
                Item item=files.get(slot);
                try(RandomAccessFile in=new RandomAccessFile(item.file,"r")) {
                    while(offset<item.size) {
                        int n=Math.min(CHUNK,item.size-offset);
                        byte[] bytes=readAt(in,offset,n);
                        JSONObject body=item.metadata(slot).put("action","chunk").put("requestId",requestId).put("uploadId",uploadId)
                                .put("hostId",t.hostId).put("sessionId",t.session).put("workspaceDir",t.workspace)
                                .put("offset",offset).put("dataB64",Base64.getEncoder().encodeToString(bytes));
                        progress.accept("上传 "+(slot+1)+"/"+files.size()+" · "+(offset*100L/item.size)+"%　"+item.name);
                        JSONObject r=sender.send(body);
                        check(r!=null && Boolean.TRUE.equals(r.opt("ok")) && item.sha256.equals(r.opt("sha256"))
                                && number(r,"offset",offset) && number(r,"nextOffset",offset+n)
                                && Boolean.valueOf(offset+n==item.size).equals(r.opt("complete"))
                                && uploadId.equals(r.opt("uploadId")) && same(r,"requestId",requestId) && same(r,"hostId",t.hostId)
                                && same(r,"sessionId",t.session) && same(r,"workspaceDir",t.workspace)
                                && (!r.has("slot") || number(r,"slot",slot)),
                                "电脑的分片确认与本次资料不符，已停止，未投递。");
                        offset+=n;
                    }
                }
                offset=0;slot++;
            }
            progress.accept("资料已暂存 "+slot+"/"+files.size()+" · 正在投递至原会话");
        }
        JSONObject message(Target t) throws Exception {
            target(t);
            check(slot==files.size(),"资料尚未全部暂存，不能投递。");
            JSONArray a=new JSONArray();
            for(int i=0;i<files.size();i++)a.put(files.get(i).metadata(i));
            return RemoteCodexChat.body(t,RemoteCodexChat.Receipt.pending(requestId,""),DEFAULT_TEXT)
                    .put("text",text).put("uploadId",uploadId).put("attachments",a);
        }
        String delivery(Target t,JSONObject response) {
            target(t);
            String status=response.optString("deliveryStatus","");
            String state=response.optString("state","");
            check(slot==files.size() && Boolean.TRUE.equals(response.opt("ok"))
                    && uploadId.equals(response.opt("uploadId")) && Boolean.TRUE.equals(response.opt("attachmentsAccepted"))
                    && number(response,"acceptedAttachmentCount",files.size())
                    && RemoteCodexChat.workspaceMatches(t.workspace,response) && requestId.equals(response.opt("requestId"))
                    && t.session.equals(response.optString("sessionId",response.optString("conversationId","")))
                    && same(response,"conversationId",t.session) && t.hostId.equals(response.opt("hostId"))
                    && !status.isEmpty() && !status.startsWith("created_") && !status.startsWith("failed")
                    && !status.equals("queued_timeline") && !state.equals("failed") && !state.equals("rejected")
                    && !response.optString("deliveryId","").trim().isEmpty(),
                    "资料已暂存，未核对到对应原会话的完整投递回执。");
            String detail=Boolean.TRUE.equals(response.opt("readConfirmed")) ? "原会话已签收"
                    : status.startsWith("queued_") ? "原会话已排队，待签收" : "已投递，待签收";
            return files.size()+" 份资料 · "+detail+" · 投递号 "+response.optString("deliveryId");
        }
    }
}
