package io.github.shellmind;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 离线演示模式状态机 (OfflineDemoController)：
 * 1. 供未连接电脑也未填模型密钥的新手一键体验完整的多步进度、原生审批卡片与记忆出处脚印闭环；
 * 2. 所有演示对话、审批选择与记忆标过时均严格隔离在内存态，零写入 HarnessSessionStore、
 *    CommandCoordinator.SESSION_HISTORY、DualMemoryVault 与 SharedPreferences；
 * 3. 退出演示后彻底清零，原样回到清爽空态。
 */
public final class OfflineDemoController {

    public static final String DEMO_QUESTION_ID = "demo-approval-route-1";

    public static final class DemoMessage {
        public final boolean isUser;
        public final String sender;
        public final String body;
        public final List<ExoRemoteClient.MemoryRef> memoryRefs;

        public DemoMessage(boolean isUser, String sender, String body, List<ExoRemoteClient.MemoryRef> memoryRefs) {
            this.isUser = isUser;
            this.sender = sender != null ? sender : "";
            this.body = body != null ? body : "";
            this.memoryRefs = memoryRefs != null
                    ? Collections.unmodifiableList(new ArrayList<>(memoryRefs))
                    : Collections.emptyList();
        }
    }

    public static final class DemoProgressStep {
        public final String summary;
        public final String detail;
        public final boolean active;

        public DemoProgressStep(String summary, String detail, boolean active) {
            this.summary = summary;
            this.detail = detail;
            this.active = active;
        }
    }

    private boolean active = false;
    private int stepIndex = 0;
    private boolean approvalResolved = false;
    private final List<DemoMessage> messages = new ArrayList<>();
    private final List<ExoRemoteClient.MemoryRef> demoMemoryRefs = new ArrayList<>();
    private final List<DemoProgressStep> steps = Arrays.asList(
            new DemoProgressStep(
                    "正在整理行程并核对常用习惯（1/3）",
                    "步骤 1/3：已读取示例行程要点（今晚 19:30 高铁站出发、需顺路打印材料）。",
                    true),
            new DemoProgressStep(
                    "正在等待你确认出行方案（2/3）",
                    "步骤 2/3：已匹配 2 条示例长期偏好，正在等待你在下方卡片点选首选方案。",
                    true),
            new DemoProgressStep(
                    "已完成行程整理与备忘核对（3/3）",
                    "步骤 3/3：已按你的选择生成最终安排，本演示未写入任何真实记录。",
                    false)
    );

    public boolean isActive() {
        return active;
    }

    public int getStepIndex() {
        return stepIndex;
    }

    public boolean isApprovalResolved() {
        return approvalResolved;
    }

    public List<DemoMessage> getMessages() {
        return Collections.unmodifiableList(new ArrayList<>(messages));
    }

    public DemoProgressStep getCurrentProgress() {
        if (!active) return null;
        int idx = Math.max(0, Math.min(steps.size() - 1, stepIndex));
        return steps.get(idx);
    }

    public List<ExoRemoteClient.EngineQuestion> getPendingQuestions() {
        if (!active || approvalResolved) return Collections.emptyList();
        ExoRemoteClient.EngineQuestion q = new ExoRemoteClient.EngineQuestion(
                DEMO_QUESTION_ID,
                "是否按习惯优先采用地铁直达方案？",
                "检测到高峰期打车预计堵车 25 分钟；地铁 4 号线直达高铁站约 32 分钟且更准点。",
                "离线演示引擎",
                Arrays.asList("按习惯坐地铁", "改用打车方案")
        );
        return Collections.singletonList(q);
    }

    /**
     * 进入离线演示模式：仅在内存组装演示对话、待拍板审批卡与示例记忆脚印，绝不落盘。
     */
    public void enterDemo() {
        active = true;
        stepIndex = 1;
        approvalResolved = false;
        messages.clear();
        demoMemoryRefs.clear();

        demoMemoryRefs.add(new ExoRemoteClient.MemoryRef(
                "demo-mem-transit",
                "cortex/domains/demo-travel.md",
                "出行路线偏好（示例）",
                "高峰期去车站或机场优先选择地铁和高铁，确保准点到达。",
                "演示记忆",
                false
        ));
        demoMemoryRefs.add(new ExoRemoteClient.MemoryRef(
                "demo-mem-style",
                "cortex/canon/demo-style.md",
                "汇报风格习惯（示例）",
                "先给结论再列时间节点，保持简短清晰，方便单手快速扫读。",
                "演示记忆",
                false
        ));

        messages.add(new DemoMessage(
                true,
                "你",
                "帮我安排今晚 19:30 去高铁站的出发时间，顺便提醒打印报销单。",
                Collections.emptyList()
        ));
        messages.add(new DemoMessage(
                false,
                "离线演示助手",
                "结论：建议 18:10 出发，先顺路打印报销单再乘地铁前往，19:05 前即可到达候车厅。\n\n"
                        + "- 18:10 携带证件与报销材料出门\n"
                        + "- 18:15 路过打印店取双面报销单（约 8 分钟）\n"
                        + "- 18:25 乘坐地铁直达高铁站，预留 25 分钟安检进站\n\n"
                        + "你可以在下方进度条点「展开」查看进度细节，在下方卡片直接拍板，或点左下角「参考了 2 条记忆」查看出处。",
                demoMemoryRefs
        ));
    }

    /**
     * 在演示态点击原生审批卡片按钮：纯内存响应，零网络请求、零真实写盘。
     */
    public DemoMessage resolveDemoApproval(String choice) {
        if (!active || approvalResolved) return null;
        approvalResolved = true;
        stepIndex = 2;
        String cleanChoice = choice != null ? choice.trim() : "按习惯坐地铁";
        String reply;
        if (cleanChoice.contains("打车")) {
            reply = "已按你的选择切换为打车方案：建议提前至 17:55 叫车出门，避开晚高峰路口拥堵，预计 18:55 抵达高铁站。";
        } else {
            reply = "已确认采用地铁直达方案：18:10 出门取打印件后乘 4 号线直达，准点率更高。点顶部「退出演示」即可回到清爽空态。";
        }
        DemoMessage msg = new DemoMessage(false, "离线演示助手", reply, Collections.emptyList());
        messages.add(msg);
        return msg;
    }

    /**
     * 在演示态将某条示例记忆标为过时（仅改内存副本，绝不触碰 DualMemoryVault）。
     */
    public boolean markDemoMemoryStale(String refId, boolean stale) {
        if (!active || refId == null || refId.trim().isEmpty()) return false;
        String target = refId.trim();
        for (int i = 0; i < demoMemoryRefs.size(); i++) {
            ExoRemoteClient.MemoryRef cur = demoMemoryRefs.get(i);
            if (target.equals(cur.id) || target.equals(cur.path)) {
                demoMemoryRefs.set(i, new ExoRemoteClient.MemoryRef(
                        cur.id, cur.path, cur.title, cur.summary, cur.category, stale));
                return true;
            }
        }
        return false;
    }

    public List<ExoRemoteClient.MemoryRef> getDemoMemoryRefs() {
        return Collections.unmodifiableList(new ArrayList<>(demoMemoryRefs));
    }

    /**
     * 退出演示模式：彻底清空内存状态，不留任何痕迹。
     */
    public void exitDemo() {
        active = false;
        stepIndex = 0;
        approvalResolved = false;
        messages.clear();
        demoMemoryRefs.clear();
    }
}
