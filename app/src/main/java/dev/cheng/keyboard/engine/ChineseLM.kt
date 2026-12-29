package dev.cheng.keyboard.engine

import java.time.DayOfWeek
import java.time.LocalDateTime
import java.util.Locale
import kotlin.math.ln

/**
 * Local Chinese-language knowledge shared by candidate generation, sentence composition and
 * next-word association. It is entirely on-device: hand-curated tables, no network calls.
 */
internal object ChineseLM {

    /**
     * Everyday continuations after a context word. Order follows typical usage likelihood:
     * the same table powers context re-ranking, DP transitions and association candidates.
     */
    private val NEXT_HINTS: Map<String, List<String>> = mapOf(
        // Pronouns and people
        "我" to listOf("们", "的", "是", "在", "也", "觉得", "想", "知道", "不", "要", "会", "可以", "已经", "现在", "今天", "明天", "真的", "希望", "认为", "喜欢", "爱", "没有", "还有", "有点", "先", "马上", "刚才", "一直"),
        "你" to listOf("们", "的", "好", "是", "在", "有", "觉得", "看", "说", "要", "会", "可以", "知道", "想", "怎么", "为什么", "最近", "今天"),
        "他" to listOf("们", "的", "是", "在", "说", "也", "不", "有", "会", "要", "觉得", "已经", "想", "看", "这个", "那个"),
        "她" to listOf("们", "的", "是", "在", "说", "也", "不", "有", "会", "要", "觉得", "已经", "想", "看", "这个", "那个"),
        "它" to listOf("的", "们", "是", "在", "也", "不", "有", "会", "要", "可以", "已经", "想", "让", "把", "被"),
        "我们" to listOf("的", "是", "在", "都", "一起", "可以", "要", "会", "已经", "需要", "应该", "公司", "团队", "今天", "明天", "现在", "也", "不", "有"),
        "你们" to listOf("的", "好", "是", "在", "要", "会", "可以", "公司", "团队", "最近", "怎么", "有", "也", "不"),
        "他们" to listOf("的", "是", "在", "都", "也", "已经", "会", "要", "可以", "公司", "团队", "一起"),
        "她们" to listOf("的", "是", "在", "都", "也", "已经", "会", "要", "可以", "一起"),
        "大家" to listOf("好", "都", "的", "一", "一起", "看看", "注意", "知道", "觉得", "可以", "要", "来", "说", "在"),
        "自己" to listOf("的", "也", "是", "在", "觉得", "知道", "想", "能", "可以", "去", "做", "看", "有", "不"),
        "别人" to listOf("的", "家", "都", "在", "说", "怎么", "看", "觉得", "也", "不", "会", "能"),
        "朋友" to listOf("的", "们", "都", "在", "说", "一起", "介绍", "推荐", "发", "来", "去", "很", "是"),
        "老师" to listOf("好", "的", "说", "们", "也", "在", "让", "给", "问", "讲", "教", "很", "是"),
        "同学" to listOf("们", "的", "都", "在", "说", "一起", "很", "是", "来", "去"),
        "家人" to listOf("的", "们", "都", "在", "一起", "很", "是", "支持", "健康"),
        "孩子" to listOf("们", "的", "是", "在", "也", "很", "都", "要", "会", "已经", "还", "小", "上", "学习"),
        "公司" to listOf("的", "是", "在", "也", "有", "会", "要", "已经", "成立", "发展", "员工", "产品", "业务", "里"),
        "团队" to listOf("的", "是", "在", "都", "也", "会", "要", "一起", "合作", "成员", "建设", "努力"),

        // Function words and verbs
        "不" to listOf("是", "用", "会", "要", "知道", "好", "错", "过", "行", "太", "能", "可以", "想", "需要", "应该", "一定", "再", "都", "没有", "觉得"),
        "没有" to listOf("问题", "办法", "关系", "什么", "人", "时间", "必要", "想到", "看到", "听到", "任何", "一个", "了"),
        "没" to listOf("关系", "问题", "事", "有", "什么", "办法", "想到", "看到", "时间", "用", "钱", "人"),
        "可以" to listOf("的", "吗", "了", "去", "来", "做", "用", "看", "说", "帮", "理解", "接受", "考虑", "试试"),
        "能" to listOf("不", "够", "否", "力", "做", "让", "帮", "看", "用", "理解", "感受", "接受", "在"),
        "会" to listOf("的", "是", "有", "不会", "来", "去", "做", "说", "觉得", "让", "被", "更", "越来越", "在"),
        "要" to listOf("的", "是", "去", "来", "做", "不要", "注意", "知道", "说", "看", "什么", "么", "多久"),
        "想" to listOf("要", "去", "说", "知道", "问", "看", "做", "起", "到", "办法", "念", "你", "他"),
        "说" to listOf("的", "是", "什么", "话", "了", "得", "明", "完", "到", "一下", "实话"),
        "看" to listOf("的", "到", "起来", "着", "一下", "看", "完", "了", "见", "出", "来", "似", "上去"),
        "知道" to listOf("的", "吗", "了", "什么", "你", "不", "该", "怎么", "为什么", "他", "这个"),
        "觉得" to listOf("很", "有", "自己", "这个", "不", "挺", "还", "有点", "应该", "是", "怎么样", "如何"),
        "希望" to listOf("你", "大家", "可以", "能够", "我们", "一切", "如此", "明天", "以后"),
        "需要" to listOf("的", "你", "我们", "时间", "帮助", "注意", "考虑", "更多", "一个", "什么", "我"),
        "应该" to listOf("是", "的", "会", "可以", "能", "有", "去", "做", "不", "没问题"),
        "已经" to listOf("在", "完成", "开始", "结束", "发", "到", "有", "没有", "很久", "几天", "过去"),
        "正在" to listOf("输入", "打字", "学习", "工作", "看", "吃", "开会", "处理", "进行", "测试", "下载"),
        "还是" to listOf("不", "要", "有", "没有", "你", "我们", "先", "去", "说", "可以", "算", "什么"),
        "就是" to listOf("说", "这样", "这个", "不", "觉得", "有点", "因为", "这么", "那么", "你"),
        "不是" to listOf("很", "你", "我", "他", "这样", "吗", "的", "什么", "说", "因为", "问题", "吧"),
        "因为" to listOf("你", "我们", "他", "这个", "我", "它", "没有", "天气", "今天", "太", "所以"),
        "所以" to listOf("我", "我们", "你", "说", "要", "不", "才", "就", "现在", "还是", "需要"),
        "但是" to listOf("我", "你", "他", "也", "还", "不", "要", "可以", "现在", "这个", "为什么"),
        "如果" to listOf("你", "有", "没有", "可以", "需要", "不", "是", "我们", "明天", "什么"),
        "然后" to listOf("我", "你", "我们", "说", "再", "去", "把", "给", "就", "可以", "呢"),
        "还有" to listOf("什么", "就是", "一个", "很多", "没有", "呢", "吗", "你", "我", "这", "其他"),

        // Time, weather and daily life
        "今天" to listOf("天气", "晚上", "下午", "早上", "中午", "是", "我", "你", "要", "有", "很", "吃", "去", "加班", "休息", "的", "下雨", "晴"),
        "明天" to listOf("见", "早上", "下午", "晚上", "要", "去", "会", "我", "你", "是", "有空", "上班", "开始", "继续", "再"),
        "昨天" to listOf("晚上", "下午", "早上", "的", "我", "你", "去", "在", "已经", "也", "那", "发生", "刚"),
        "前天" to listOf("晚上", "下午", "早上", "的", "我", "你", "去", "在"),
        "后天" to listOf("早上", "下午", "晚上", "见", "就", "是", "要", "去"),
        "今晚" to listOf("的", "我", "你", "要", "去", "吃", "睡", "加班", "有空", "几点", "一起"),
        "现在" to listOf("是", "的", "几", "开始", "去", "在", "都", "已经", "没有", "还", "可以", "就", "马上", "先"),
        "刚才" to listOf("我", "你", "他", "的", "看", "说", "去", "在", "不", "已经", "发"),
        "早上" to listOf("好", "的", "去", "我", "你", "要", "八点", "几点", "吃", "起床", "上班", "起来"),
        "上午" to listOf("的", "我", "要", "去", "在", "有", "十点", "会议", "开会", "上班", "好"),
        "中午" to listOf("好", "的", "吃", "要", "去", "我", "你", "十二点", "休息", "饭", "在"),
        "下午" to listOf("好", "的", "我", "你", "要", "去", "在", "有", "三点", "开会", "上班", "见"),
        "晚上" to listOf("好", "的", "我", "你", "要", "去", "吃", "有", "见", "几点", "一起", "睡觉", "没事"),
        "天气" to listOf("很", "真", "不错", "好", "预报", "怎么样", "转", "太", "越来越", "热", "冷"),
        "时间" to listOf("是", "不", "过", "了", "安排", "比较", "有点", "还", "已经", "紧", "地点", "和", "表"),
        "时候" to listOf("的", "我", "你", "再", "不", "还", "已经", "到了", "会", "可以", "说", "见"),
        "周末" to listOf("有空", "愉快", "快乐", "去", "要", "的", "有", "一起", "见", "好", "休息"),
        "生日" to listOf("快乐", "礼物", "蛋糕", "派对", "那天", "的", "是", "好"),
        "新年" to listOf("快乐", "好", "的", "祝福", "里"),
        "春节" to listOf("快乐", "的", "快到了", "假期", "回家", "期间"),
        "这里" to listOf("的", "有", "是", "在", "可以", "不", "我", "你", "来", "很", "环境", "风景"),
        "那里" to listOf("的", "有", "是", "在", "可以", "不", "我", "你", "去", "很"),
        "家里" to listOf("的", "有", "没", "人", "都", "在", "很", "挺", "好", "打电话"),
        "回家" to listOf("的", "了", "去", "吃饭", "睡觉", "看看", "一趟", "休息"),
        "吃饭" to listOf("了", "吧", "去", "没", "什么", "吗", "的地方", "时间", "一起"),
        "睡觉" to listOf("了", "吧", "去", "时间", "前", "呢", "吗", "好"),
        "上班" to listOf("了", "去", "的", "时间", "路上", "族", "很", "辛苦", "累", "吗"),
        "下班" to listOf("了", "后", "以后", "回家", "去", "时间", "没", "吗"),
        "工作" to listOf("的", "很", "是", "内容", "时间", "上", "认真", "需要", "顺利", "如何", "怎么样", "中"),
        "学习" to listOf("的", "很", "是", "进步", "方法", "成绩", "能力", "新", "一下", "时间", "努力"),
        "开会" to listOf("时间", "了", "地点", "吗", "的事", "讨论", "研究", "到", "去了", "吧"),
        "休息" to listOf("一下", "吧", "会儿", "时间", "好", "了", "吗", "身体", "日"),
        "有空" to listOf("吗", "的话", "一起", "来", "去", "常", "再说", "没", "不", "记得"),
        "一起" to listOf("去", "吃饭", "玩", "学习", "工作", "看看", "努力", "加油", "吧", "来", "做", "讨论"),
        "开始" to listOf("了", "的", "工作", "学习", "新", "时间", "吧", "写", "使用", "测试", "运行"),
        "结束" to listOf("了", "后", "时间", "以后", "的时候", "得"),
        "准备" to listOf("好", "去", "一下", "工作", "明天", "出发", "开始", "考试", "睡觉", "什么"),
        "马上" to listOf("就", "到", "出发", "去", "回来", "开始", "处理", "给你", "来"),
        "加油" to listOf("吧", "啊", "哦", "呀", "努力", "工作"),
        "谢谢" to listOf("你", "大家", "您", "你的", "啦", "了", "支持", "帮助", "关注", "分享", "老师", "老板"),
        "辛苦" to listOf("了", "啦", "你了", "大家", "大家了", "你"),
        "对不起" to listOf("我", "了", "你", "嘛", "啊", "呢"),
        "没关系" to listOf("的", "了", "啦", "啊", "吧", "呢"),
        "请问" to listOf("一下", "你", "您", "这个", "这里", "怎么", "什么", "附近", "几点", "有没有"),
        "你好" to listOf("吗", "啊", "呀", "世界", "朋友", "请问", "欢迎", "新年好"),
        "您好" to listOf("吗", "啊", "呀", "请问", "欢迎", "感谢", "我们", "能"),
        "没问题" to listOf("的", "了", "啦", "吧", "啊", "呢"),
        "不好意思" to listOf("啊", "打扰", "让", "我", "了", "啦", "吧", "久等", "这么晚", "请问"),
        "什么" to listOf("时候", "意思", "样", "事", "东西", "都", "都行", "都可以", "是", "吗", "怎么", "情况", "原因", "地方"),
        "怎么" to listOf("样", "办", "回事", "说", "去", "走", "了", "解决", "处理", "联系", "弄", "才能"),
        "为什么" to listOf("不", "会", "要", "呢", "这么", "这样", "啊", "呀", "总是", "没有", "是"),
        "哪里" to listOf("有", "的", "人", "可以", "买", "能", "去", "啊", "呀", "吗"),
        "多少" to listOf("钱", "个", "人", "时间", "天", "岁", "次", "年", "小时", "分", "呢"),
        "几个" to listOf("人", "小时", "问题", "点", "步骤", "月", "部分", "建议"),
        "一个" to listOf("人", "月", "问题", "很", "新", "小", "大", "好", "星期", "小时", "方法", "团队", "项目", "系统"),
        "这个" to listOf("问题", "是", "很", "可以", "需要", "时候", "东西", "方法", "功能", "软件", "方案", "不错", "工作", "过程"),
        "那个" to listOf("人", "是", "时候", "问题", "地方", "东西", "我们", "怎么", "呢", "什么"),
        "这么" to listOf("说", "多", "久", "大", "好", "晚", "长", "重要", "厉害", "快", "高", "难", "开心"),
        "那么" to listOf("就", "我们", "你", "多", "大", "好", "晚", "长", "吧", "厉害", "重要", "呢"),
        "非常" to listOf("好", "感谢", "重要", "不错", "满意", "喜欢", "开心", "支持", "期待", "清楚"),
        "很" to listOf("好", "多", "大", "重要", "喜欢", "高兴", "久", "快", "清楚", "明显", "不错", "心", "开心", "累", "忙"),
        "真的" to listOf("很", "吗", "是", "不", "谢谢", "对不起", "不好意思", "喜欢", "觉得", "太", "太好了"),
        "有点" to listOf("冷", "热", "累", "忙", "困", "饿", "不", "小", "儿", "奇怪", "难", "尴尬", "失望", "远"),
        "比较" to listOf("好", "多", "大", "重要", "喜欢", "方便", "难", "忙", "累", "合适", "稳定", "正常"),
        "最好" to listOf("的", "是", "去", "能", "不要", "别", "先", "在", "选择", "办法", "提前"),
        "一下" to listOf("吧", "吗", "这", "子", "怎么", "什么", "情况", "下"),
        "看看" to listOf("吧", "这个", "有没有", "你", "他", "情况", "效果", "能不能", "去", "再说"),
        "试试" to listOf("吧", "看", "这个", "能不能", "新的", "方法"),
        "认为" to listOf("这", "这个", "是", "不", "很", "应该", "可以", "什么", "他", "这样"),
        "表示" to listOf("感谢", "支持", "同意", "欢迎", "遗憾", "关心", "关注", "祝", "歉意", "非常"),

        // Devices, work and objects
        "手机" to listOf("号", "号码", "没电", "丢了", "坏了", "可以", "上的", "里", "屏幕", "电池", "支付", "在"),
        "电脑" to listOf("上", "里", "屏幕", "系统", "软件", "前", "没电", "坏了", "卡", "连接", "编程"),
        "输入法" to listOf("很", "的", "是", "不错", "好用", "可以", "支持", "功能", "候选", "词库", "设计", "问题"),
        "软件" to listOf("的", "很", "是", "可以", "好用", "测试", "更新", "安装", "下载", "功能", "设计", "开发"),
        "问题" to listOf("是", "的", "不", "很", "解决", "需要", "怎么", "如何", "可以", "已经", "严重", "出现"),
        "事情" to listOf("的", "很", "是", "就", "已经", "怎么", "处理", "解决", "不", "都", "吧", "吗"),
        "东西" to listOf("的", "很", "是", "都", "不", "就", "在", "那里", "丢", "买", "吃", "好"),
        "地方" to listOf("的", "很", "是", "不", "有", "可以", "去", "这里", "那里", "不错", "远", "近", "漂亮"),
        "结果" to listOf("很", "是", "的", "出来了", "不错", "不", "怎么", "如何", "发现", "显示", "证明"),
        "效果" to listOf("很", "不错", "不好", "怎么样", "明显", "非常", "好", "还", "不", "如何"),
        "办法" to listOf("的", "是", "没有", "总有", "可以", "想", "解决", "这", "不错", "比"),
        "方法" to listOf("的", "很", "是", "可以", "不错", "简单", "有效", "正确", "适合", "另一", "需要"),
        "原因" to listOf("是", "很", "不", "可能", "由于", "有", "两个", "这个", "分析"),
        "意思" to listOf("是", "的", "不", "吗", "啊", "吧", "呢", "我", "什么", "没"),
        "抱歉" to listOf("打扰", "了", "啊", "让", "给", "这么晚"),
        "欢迎" to listOf("大家", "来到", "使用", "你", "您", "光临", "加入", "随时", "继续", "反馈"),
        "恭喜" to listOf("你", "您", "发财", "顺利通过", "毕业", "升职", "新"),
        "祝" to listOf("你", "您", "大家", "福", "愿", "工作顺利", "身体健康", "新年快乐", "生日快乐", "好运"),
        "生日快乐" to listOf("啊", "呀", "哦", "祝你", "健康", "开心", "快乐"),
        "晚安" to listOf("好梦", "啦", "咯", "啊", "早点", "明天见"),
        "早安" to listOf("朋友", "大家"),
        "再见" to listOf("啦", "了", "啊", "吧", "明天见", "朋友"),
        "明天见" to listOf("啦", "啊", "吧", "了", "哦"),
        "回见" to listOf("啦", "啊"),

        // Common context-disambiguation cues used by tests and everyday typing
        "一" to listOf("样", "起", "再", "些", "个", "直", "定", "般", "边", "点", "就", "是", "切", "部分", "方面"),
        "有" to listOf("事", "的", "些", "点", "人", "时", "时候", "一个", "没有", "了", "空", "用", "关", "意思"),
        "考" to listOf("试", "虑", "察", "量", "入", "研", "勤", "验"),
        "打" to listOf("开", "算", "电话", "工", "扰", "击", "字", "车", "包", "折", "招呼"),
        "开" to listOf("会", "始", "关", "心", "口", "展", "发", "放", "通", "车", "学", "门", "玩笑", "销"),
        "快" to listOf("点", "乐", "速", "到", "来", "去", "走", "说", "睡", "吃", "递", "心里", "了"),
        "同" to listOf("意", "时", "样", "学", "事", "志", "级", "步", "仁", "居", "盟", "情", "感", "款"),
        "觉" to listOf("得", "察", "醒", "悟"),
        "数" to listOf("学", "据", "字", "量", "值", "码", "组", "表", "据库", "一数二"),
    )

    private val QUICK_SLANG: Map<String, List<String>> = mapOf(
        "hh" to listOf("哈哈"),
        "hhh" to listOf("哈哈哈"),
        "hhhh" to listOf("哈哈哈哈"),
        "xswl" to listOf("笑死我了"),
        "yyds" to listOf("永远的神"),
        "awsl" to listOf("啊我死了"),
        "nsdd" to listOf("你说得对"),
        "dbq" to listOf("对不起"),
        "zqsg" to listOf("真情实感"),
        "plmm" to listOf("漂亮妹妹"),
        "srds" to listOf("虽然但是"),
        "yysy" to listOf("有一说一"),
        "xdm" to listOf("兄弟们"),
        "jrm" to listOf("家人们"),
        "dssq" to listOf("大势所趋"),
        "gkd" to listOf("搞快点"),
        "kdl" to listOf("磕到了"),
    )

    private val DEGREE_START_CHARS = "很太真不多快慢好早晚远近高低大小长短冷热累忙完到出起来去下上过对错".toSet()
    private val DEGREE_WORDS = listOf("非常", "特别", "要命", "厉害", "不得了", "可以", "不错", "清楚", "明白", "舒服", "开心")
    private val ACTION_CHARS = "走说笑看想做吃喝睡起去来学工读写听讲唱跳跑飞打拉推开关买用找帮问答变流飘摇摸点拿放坐站等住进出现发成有要能会爱恨怕闹玩游".toSet()
    private val VERB_BEFORE_DE = "跑走说想做写唱跳笑哭看听讲读吃喝睡长来去起站坐躺累忙高兴快乐急气难好快慢早到晚".toSet()
    private val FEMALE_CUES = "她妈姐妹婆姨奶女嫂姑妻".toSet()
    private val MALE_CUES = "他爸哥弟叔伯爷男".toSet()
    private val REPEAT_NEXT = setOf("见", "次", "说", "来", "去", "三", "接", "会", "试", "看", "想", "问", "打", "发", "写", "做", "考虑", "联系", "努力")
    private val WRONG_ZAI_NEXT = setOf("见", "次", "三", "接")
    private val MANNER_ADVERBS = listOf(
        "认真", "仔细", "努力", "积极", "主动", "顺利", "清楚", "正确", "成功", "简单", "直接", "自然",
        "亲切", "友好", "热情", "高兴", "开心", "愉快", "轻松", "安静", "平静", "勇敢", "坚强", "坚定",
        "彻底", "充分", "合理", "有效", "迅速", "快速", "默默", "悄悄", "轻轻", "静静", "渐渐", "慢慢",
        "赶紧", "赶快", "连忙", "急忙", "特意", "故意", "纷纷", "陆续", "逐渐", "不断",
    )

    fun quickPhrases(letters: String, now: LocalDateTime): List<String> {
        return when (letters) {
            "rq", "riqi" -> listOf(
                String.format(Locale.ROOT, "%04d-%02d-%02d", now.year, now.monthValue, now.dayOfMonth),
                "${now.year}年${now.monthValue}月${now.dayOfMonth}日",
                String.format(Locale.ROOT, "%04d/%02d/%02d", now.year, now.monthValue, now.dayOfMonth),
            )
            "sj", "shijian" -> listOf(
                String.format(Locale.ROOT, "%02d:%02d", now.hour, now.minute),
                String.format(Locale.ROOT, "%02d:%02d:%02d", now.hour, now.minute, now.second),
            )
            "xq", "xingqi" -> {
                val day = when (now.dayOfWeek) {
                    DayOfWeek.MONDAY -> "一"
                    DayOfWeek.TUESDAY -> "二"
                    DayOfWeek.WEDNESDAY -> "三"
                    DayOfWeek.THURSDAY -> "四"
                    DayOfWeek.FRIDAY -> "五"
                    DayOfWeek.SATURDAY -> "六"
                    DayOfWeek.SUNDAY -> "日"
                }
                val zhou = if (day == "日") "天" else day
                listOf("星期$day", "周$zhou")
            }
            else -> QUICK_SLANG[letters].orEmpty()
        }
    }

    fun associationHints(
        context: String,
        ngram: ChineseNgram = ChineseNgram.Empty,
        lm: BinaryLM = BinaryLM.Empty,
    ): List<String> {
        if (context.isBlank()) return emptyList()
        val ctx = extractTrailingCjk(context.trim(), maxChars = 4)
        if (ctx.isEmpty()) return emptyList()
        val out = ArrayList<String>(16)
        val seen = HashSet<String>()
        for (len in minOf(4, ctx.length) downTo 1) {
            val hints = NEXT_HINTS[ctx.takeLast(len)] ?: continue
            for (hint in hints) {
                if (hint.isNotEmpty() && seen.add(hint)) {
                    out += hint
                    if (out.size >= 16) return out
                }
            }
        }
        // Real-corpus binary LM fills unseen contexts before legacy mined n-gram fallback.
        if (out.size < 16 && !lm.isEmpty) {
            for (hint in lm.nextWords(context, 16)) {
                if (hint != ctx && seen.add(hint)) {
                    out += hint
                    if (out.size >= 16) return out
                }
            }
        }
        if (out.size < 16) {
            for (hint in ngram.nextWords(context, 16)) {
                if (hint != ctx && seen.add(hint)) {
                    out += hint
                    if (out.size >= 16) break
                }
            }
        }
        return out
    }

    /** Bonus in effective score units for a candidate given the preceding Chinese context. */
    fun contextBonus(
        context: String,
        text: String,
        ngram: ChineseNgram = ChineseNgram.Empty,
        lm: BinaryLM = BinaryLM.Empty,
        gramLm: GramLM = GramLM.Empty,
    ): Double {
        if (context.isEmpty() || text.isEmpty()) return 0.0
        var bonus = bestCollocation("", context, text, ngram, lm, exactPrev = false)
        val ctx = extractTrailingCjk(context, maxChars = 7)
        if (!gramLm.isEmpty && ctx.isNotEmpty()) {
            val gramGain = gramLm.collocationGain(ctx, text)
            if (gramGain > 0.0) {
                bonus = if (bonus > 0.0) {
                    maxOf(bonus, gramGain) + 0.20 * minOf(bonus, gramGain)
                } else {
                    gramGain
                }
            }
        }
        val shortCtx = if (ctx.length > 4) ctx.takeLast(4) else ctx
        if (shortCtx.isNotEmpty()) {
            val last = shortCtx.last()
            if (text == "她" && last in FEMALE_CUES) bonus += 4.0
            else if (text == "他" && last in MALE_CUES) bonus += 2.5
            if (text == "地" && shortCtx.length >= 2 && MANNER_ADVERBS.any { shortCtx.endsWith(it) }) bonus += 3.5
        }
        return bonus
    }

    /** Transition score used while composing sentences or abbreviated phrases. */
    fun transitionBonus(
        prevText: String,
        nextText: String,
        ngram: ChineseNgram = ChineseNgram.Empty,
        lm: BinaryLM = BinaryLM.Empty,
    ): Double {
        if (prevText.isEmpty() || nextText.isEmpty()) return 0.0
        return bestCollocation("", prevText, nextText, ngram, lm, exactPrev = false) + grammarTransition(prevText, nextText)
    }

    /** Fast-path 3-gram aware transition score using pre-resolved [BinaryLM] word IDs. */
    fun transitionBonusById(
        prev2Id: Int,
        prev1Id: Int,
        nextId: Int,
        prev1: String,
        nextText: String,
        ngram: ChineseNgram = ChineseNgram.Empty,
        lm: BinaryLM = BinaryLM.Empty,
        fullPrevText: String = prev1,
    ): Double {
        if (prev1.isEmpty() || nextText.isEmpty()) return 0.0
        val hand = collocationBonus(prev1, nextText)
        val collocation = if (!lm.isEmpty) {
            val lmGain = lm.conditionalGainById(prev2Id, prev1Id, nextId)
            when {
                lmGain > 0.0 && hand > 0.0 -> maxOf(hand, lmGain) + 0.25 * minOf(hand, lmGain)
                lmGain > 0.0 -> lmGain
                hand > 0.0 -> hand
                lmGain < 0.0 -> lmGain.coerceAtLeast(-0.6)
                else -> 0.0
            }
        } else if (ngram.size > 0) {
            val weight = ngram.transition(prev1, nextText)
            if (weight <= 0.0) hand else maxOf(hand, minOf(3.2, 0.45 + 0.62 * ln(1.0 + weight / 6.0)))
        } else {
            hand
        }
        return collocation + grammarTransition(fullPrevText, nextText)
    }

    /** 3-gram aware transition score for Viterbi sentence composition. */
    fun transitionBonus(
        prev2: String,
        prev1: String,
        nextText: String,
        ngram: ChineseNgram = ChineseNgram.Empty,
        lm: BinaryLM = BinaryLM.Empty,
        fullPrevText: String = prev1,
    ): Double {
        if (prev1.isEmpty() || nextText.isEmpty()) return 0.0
        return bestCollocation(prev2, prev1, nextText, ngram, lm, exactPrev = true) +
            grammarTransition(fullPrevText, nextText)
    }

    /** Grammar score for de/地/得 inside a complete candidate sentence, in effective score units. */
    fun grammarScore(text: String): Double {
        if (text.length < 3) return 0.0
        var score = 0.0
        for (i in 1 until text.length - 1) {
            val ch = text[i]
            if (ch != '的' && ch != '地' && ch != '得') continue
            val before = text[i - 1]
            val after = text[i + 1]
            val reduplicated = i >= 2 && text[i - 2] == before
            if (reduplicated && after in ACTION_CHARS) {
                score += when (ch) {
                    '地' -> 1.10
                    '的' -> -0.60
                    else -> -0.45
                }
            }
            val verbBefore = before in VERB_BEFORE_DE
            val degreeAfter = after in DEGREE_START_CHARS || startsWithDegreeWord(text, i + 1)
            if (verbBefore && degreeAfter && !reduplicated) {
                score += when (ch) {
                    '得' -> 1.00
                    '的' -> -0.55
                    '地' -> -0.55
                    else -> 0.0
                }
            }
        }
        return score
    }

    private fun startsWithDegreeWord(text: String, index: Int): Boolean {
        for (word in DEGREE_WORDS) {
            if (text.startsWith(word, index)) return true
        }
        return false
    }

    private fun bestCollocation(
        prev2: String,
        prev1: String,
        nextText: String,
        ngram: ChineseNgram,
        lm: BinaryLM,
        exactPrev: Boolean,
    ): Double {
        val hand = collocationBonus(prev1, nextText)
        if (!lm.isEmpty) {
            val lmGain = if (exactPrev) {
                lm.conditionalGain(prev2.ifEmpty { null }, prev1, nextText)
            } else {
                lm.bigramGain(prev1, nextText)
            }
            return when {
                lmGain > 0.0 && hand > 0.0 -> maxOf(hand, lmGain) + 0.25 * minOf(hand, lmGain)
                lmGain > 0.0 -> lmGain
                hand > 0.0 -> hand
                lmGain < 0.0 -> lmGain.coerceAtLeast(-0.6)
                else -> 0.0
            }
        }
        if (ngram.size == 0) return hand
        val weight = ngram.transition(prev1, nextText)
        if (weight <= 0.0) return hand
        val data = minOf(3.2, 0.45 + 0.62 * ln(1.0 + weight / 6.0))
        return maxOf(hand, data)
    }

    private fun collocationBonus(prevText: String, nextText: String): Double {
        if (prevText.isEmpty() || nextText.isEmpty()) return 0.0
        val ctx = extractTrailingCjk(prevText, maxChars = 4)
        if (ctx.isEmpty()) return 0.0
        var best = 0.0
        for (len in minOf(4, ctx.length) downTo 1) {
            val hints = NEXT_HINTS[ctx.takeLast(len)] ?: continue
            for ((index, hint) in hints.withIndex()) {
                val matched = when {
                    nextText == hint -> 1.0
                    hint.length >= 2 && nextText.startsWith(hint) -> 0.72
                    nextText.length >= 2 && hint.startsWith(nextText) -> 0.55
                    nextText.length == 1 && hint.length >= 2 && hint[0] == nextText[0] -> 0.22
                    hint.length == 1 && nextText.length >= 2 && nextText[0] == hint[0] -> 0.30
                    else -> 0.0
                }
                if (matched > 0.0) {
                    val weight = (3.0 - 0.14 * index).coerceAtLeast(0.7)
                    val lengthBoost = 1.0 + 0.12 * (len - 1)
                    val value = matched * weight * lengthBoost
                    if (value > best) best = value
                }
            }
        }
        return best
    }

    private fun grammarTransition(prevText: String, nextText: String): Double {
        if (prevText.isEmpty() || nextText.isEmpty()) return 0.0
        var bonus = 0.0
        val last = prevText.last()
        if (last == '的' || last == '地' || last == '得') {
            val beforeIndex = prevText.length - 2
            if (beforeIndex >= 0) {
                val before = prevText[beforeIndex]
                val reduplicated = beforeIndex >= 1 && prevText[beforeIndex - 1] == before
                if (reduplicated && nextText[0] in ACTION_CHARS) {
                    bonus += when (last) {
                        '地' -> 3.0
                        '的' -> -1.6
                        else -> -1.2
                    }
                }
                val verbBefore = before in VERB_BEFORE_DE
                val degreeAfter = nextText[0] in DEGREE_START_CHARS || startsWithAnyDegreeWord(nextText)
                if (verbBefore && degreeAfter && !reduplicated) {
                    bonus += when (last) {
                        '得' -> 2.8
                        '的' -> -1.4
                        '地' -> -1.4
                        else -> 0.0
                    }
                }
            }
        }
        if (prevText.endsWith("再") && nextText in REPEAT_NEXT) bonus += 0.6
        if (prevText.endsWith("在") && nextText in WRONG_ZAI_NEXT) bonus -= 1.0
        return bonus
    }

    private fun startsWithAnyDegreeWord(text: String): Boolean {
        for (word in DEGREE_WORDS) {
            if (text.startsWith(word)) return true
        }
        return text.isNotEmpty() && text[0] in DEGREE_START_CHARS
    }
}
