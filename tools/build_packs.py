"""Build expanded built-in dictionary packs and official extended packs.

Sources:
- Manual seed rows in tools/pack_seeds/*.tsv (kept with their original frequencies).
- 雾凇拼音 (iDvel/rime-ice, GPL-3.0-only) for word/pinyin/frequency lookups.
- THUOCL (thunlp/THUOCL, MIT) IT / finance / medical / legal word lists.
- Common Chinese surname/given-name combinations for the names pack.

Requires pypinyin (MIT) only when regenerating words that are absent from the
RIME cache: pip install pypinyin. Without it those few words are skipped.
"""

from __future__ import annotations

import math
import re
import sys
import urllib.request
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CACHE = ROOT / "tools" / "cache"
THUOCL_DIR = CACHE / "thuocl"
SEEDS = ROOT / "tools" / "pack_seeds"
ASSET_PACKS = ROOT / "app" / "src" / "main" / "assets" / "dict" / "packs"
EXTENDED_PACKS = ROOT / "extended-packs"
SYLLABLES_FILE = ROOT / "app" / "src" / "main" / "assets" / "dict" / "syllables.txt"
UA = "keyboard-pack-build"

RIME_URLS = {
    "8105.dict.yaml": "https://raw.githubusercontent.com/iDvel/rime-ice/main/cn_dicts/8105.dict.yaml",
    "base.dict.yaml": "https://raw.githubusercontent.com/iDvel/rime-ice/main/cn_dicts/base.dict.yaml",
    "ext.dict.yaml": "https://raw.githubusercontent.com/iDvel/rime-ice/main/cn_dicts/ext.dict.yaml",
}
THUOCL_URLS = {
    "IT": "https://raw.githubusercontent.com/thunlp/THUOCL/master/data/THUOCL_IT.txt",
    "finance": "https://raw.githubusercontent.com/thunlp/THUOCL/master/data/THUOCL_caijing.txt",
    "medical": "https://raw.githubusercontent.com/thunlp/THUOCL/master/data/THUOCL_medical.txt",
    "legal": "https://raw.githubusercontent.com/thunlp/THUOCL/master/data/THUOCL_law.txt",
}
SHORT_OK = {"a", "e", "o", "m", "n"}
HAN_RE = re.compile(r"^[\u4e00-\u9fff]+$")

try:
    from pypinyin import lazy_pinyin as _lazy_pinyin
except ImportError:  # pragma: no cover - optional build dependency
    _lazy_pinyin = None


def download(url: str, dest: Path) -> None:
    dest.parent.mkdir(parents=True, exist_ok=True)
    if dest.exists() and dest.stat().st_size > 0:
        return
    print(f"get {url}", flush=True)
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=180) as response:
        data = response.read()
    dest.write_bytes(data)
    print(f"saved {dest.name} ({len(data)} bytes)", flush=True)


def normalize_pinyin(raw: str) -> str | None:
    text = raw.strip().lower().replace("ü", "v").replace("u:", "v").replace("，", " ")
    parts: list[str] = []
    for token in text.split():
        syllable = "".join(ch for ch in token if ch.isascii() and ch.isalpha())
        if not syllable or len(syllable) > 6:
            return None
        if not all("a" <= ch <= "z" for ch in syllable):
            return None
        if len(syllable) == 1 and syllable not in SHORT_OK:
            return None
        parts.append(syllable)
    return " ".join(parts) if parts else None


def iter_rime(path: Path):
    started = False
    saw_header = False
    with path.open(encoding="utf-8", errors="replace") as handle:
        for line in handle:
            stripped = line.strip()
            if not started:
                if stripped == "---":
                    saw_header = True
                    continue
                if stripped == "..." and saw_header:
                    started = True
                continue
            if not stripped or stripped.startswith("#"):
                continue
            cols = line.rstrip("\n").split("\t")
            if len(cols) < 2:
                continue
            word = cols[0].strip()
            if not word or not (1 <= len(word) <= 16) or not HAN_RE.match(word):
                continue
            syllables = normalize_pinyin(cols[1])
            if syllables is None or len(syllables.split()) != len(word):
                continue
            freq = 1
            if len(cols) >= 3 and cols[2].strip():
                try:
                    freq = int(float(cols[2].strip().split()[0]))
                except ValueError:
                    freq = 1
            if freq < 1:
                freq = 1
            yield word, syllables, freq


def load_valid_syllables() -> set[str]:
    return {
        line.strip().lower()
        for line in SYLLABLES_FILE.read_text(encoding="utf-8").splitlines()
        if line.strip()
    }


def load_rime() -> tuple[dict[str, tuple[str, int]], dict[str, str]]:
    for name, url in RIME_URLS.items():
        download(url, CACHE / name)
    words: dict[str, tuple[str, int]] = {}
    chars: dict[str, tuple[str, int]] = {}
    for name in ("8105.dict.yaml", "base.dict.yaml", "ext.dict.yaml"):
        for word, syllables, freq in iter_rime(CACHE / name):
            prev = words.get(word)
            if prev is None or freq > prev[1]:
                words[word] = (syllables, freq)
            if len(word) == 1:
                cprev = chars.get(word)
                if cprev is None or freq > cprev[1]:
                    chars[word] = (syllables, freq)
    char_pinyin = {ch: val[0] for ch, val in chars.items()}
    return words, char_pinyin


def load_thuocl(name: str) -> list[tuple[str, int]]:
    dest = THUOCL_DIR / f"{name}.txt"
    download(THUOCL_URLS[name], dest)
    out: list[tuple[str, int]] = []
    seen: set[str] = set()
    with dest.open(encoding="utf-8", errors="replace") as handle:
        for line in handle:
            cols = line.rstrip("\n").split("\t")
            if len(cols) < 2:
                continue
            word = cols[0].strip()
            if word in seen or not (2 <= len(word) <= 8) or not HAN_RE.match(word):
                continue
            try:
                df = int(cols[1].strip())
            except ValueError:
                continue
            seen.add(word)
            out.append((word, max(df, 1)))
    out.sort(key=lambda item: (-item[1], item[0]))
    return out


def read_seeds(name: str) -> tuple[list[tuple[str, str, int]], dict[str, str]]:
    headers: dict[str, str] = {}
    rows: list[tuple[str, str, int]] = []
    path = SEEDS / f"{name}.tsv"
    if not path.exists():
        return rows, headers
    seen: set[str] = set()
    for raw_line in path.read_text(encoding="utf-8").splitlines():
        line = raw_line.rstrip("\r")
        if not line.strip():
            continue
        if line.startswith("#"):
            body = line[1:].strip()
            if "=" in body:
                key, value = body.split("=", 1)
                headers[key.strip().lower()] = value.strip()
            continue
        cols = line.split("\t")
        if len(cols) < 2:
            continue
        word = cols[0].strip()
        syllables = normalize_pinyin(cols[1])
        try:
            freq = int(cols[2].strip()) if len(cols) >= 3 and cols[2].strip() else 50_000
        except ValueError:
            freq = 50_000
        if not syllables or word in seen:
            continue
        seen.add(word)
        rows.append((word, syllables, freq))
    return rows, headers


class PinyinResolver:
    def __init__(self, rime_words: dict[str, tuple[str, int]], valid_syllables: set[str]):
        self.rime_words = rime_words
        self.valid = valid_syllables
        self._cache: dict[str, str | None] = {}

    def resolve(self, word: str) -> str | None:
        if word in self._cache:
            return self._cache[word]
        value: str | None = None
        hit = self.rime_words.get(word)
        if hit is not None and self._is_valid(word, hit[0]):
            value = hit[0]
        elif _lazy_pinyin is not None:
            try:
                parts = []
                for item in _lazy_pinyin(word, errors="ignore"):
                    normalized = normalize_pinyin(item)
                    if normalized is None:
                        parts = []
                        break
                    parts.extend(normalized.split())
                syllables = " ".join(parts)
                if syllables and self._is_valid(word, syllables):
                    value = syllables
            except Exception:
                value = None
        self._cache[word] = value
        return value

    def _is_valid(self, word: str, syllables: str) -> bool:
        parts = syllables.split()
        return len(parts) == len(word) and all(part in self.valid for part in parts)


def make_keyword_index(strong: list[str], medium: list[str]) -> dict[str, int]:
    index: dict[str, int] = {}
    for word in strong:
        index[word] = max(index.get(word, 0), 10)
    for word in medium:
        index[word] = max(index.get(word, 0), 4)
    return index


def match_keywords(word: str, index: dict[str, int]) -> tuple[float, int, int, int, int]:
    """Return (score, max_weight, match_count, boundary_max_weight, boundary_match_count)."""
    matched: dict[str, int] = {}
    boundary: dict[str, int] = {}
    length = len(word)
    for start in range(length):
        for end in range(start + 1, min(length, start + 8) + 1):
            piece = word[start:end]
            weight = index.get(piece)
            if weight is None:
                continue
            if weight > matched.get(piece, 0):
                matched[piece] = weight
            if start == 0 or end == length:
                if weight > boundary.get(piece, 0):
                    boundary[piece] = weight
    if not matched:
        return 0.0, 0, 0, 0, 0
    weights = sorted(matched.values(), reverse=True)
    boundary_weights = sorted(boundary.values(), reverse=True)
    score = float(weights[0]) + 0.5 * sum(weights[1:])
    boundary_max = boundary_weights[0] if boundary_weights else 0
    return score, weights[0], len(weights), boundary_max, len(boundary_weights)


def split_sentences(text: str) -> list[str]:
    return [part.strip() for part in text.split() if part.strip()]


# ---------------------------------------------------------------------------
# Keyword definitions for RIME-driven and THUOCL-filtered domains.
# ---------------------------------------------------------------------------

TECH_STRONG = """
计算机 软件 硬件 网络 数据 算法 模型 编程 代码 程序 系统 平台 云计算 人工智能 机器学习 深度学习
神经网络 芯片 处理器 存储 内存 数据库 服务器 接口 协议 加密 安全 漏洞 黑客 互联网 物联网 区块链
元宇宙 虚拟现实 增强现实 操作系统 内核 编译器 开发 测试 部署 运维 容器 微服务 消息队列 缓存
分布式 并行 并发 线程 进程 路由 交换机 光纤 通信 信号 音频 视频 图像 语音 自然语言 计算机视觉
大数据 云计算 边缘计算 量子计算 机器人 自动化 传感器 嵌入式 单片机 前端 后端 全栈 框架 引擎
架构 中间件 网关 开源 版本控制 代码库 调试 性能 优化 浏览器 网页 网站 客户端 服务端 小程序
安卓 苹果 驱动 固件 主板 显卡 显示器 域名 解析 带宽 延迟 丢包 防火墙 路由器 局域网 广域网 无线
蓝牙 射频 天线 基站 卫星 导航 定位 遥感 显示屏 触摸屏 摄像头 麦克风 扬声器 电池 充电 快充 电源
散热 风扇 机箱 键盘 鼠标 打印机 扫描仪 投影仪 硬盘 固态 闪存 内存条 总线 寄存器 指令 汇编 字节
比特 编码 解码 压缩 解压 哈希 校验 对称 非对称 公钥 私钥 证书 签名 认证 授权 负载均衡 限流 熔断
降级 灰度 监控 日志 指标 链路追踪 容器编排 虚拟化 云原生 无服务器 函数计算 对象存储 块存储
文件存储 数据仓库 数据湖 数据挖掘 数据清洗 数据标注 特征工程 训练 推理 微调 蒸馏 量化 剪枝 模型压缩
强化学习 监督学习 无监督 生成式 大模型 提示词 向量 检索增强 智能体 多模态 语音识别 语音合成
图像识别 人脸识别 机器翻译 自动驾驶 智能驾驶 车联网 智能家居 可穿戴 混合现实 数字孪生 工业互联网
智能制造 集成电路 半导体 晶圆 光刻 封装 模拟电路 数字电路 鸿蒙 调度 文件系统 虚拟内存 编译 链接
解释器 虚拟机 垃圾回收 内存泄漏 死锁 竞态 原子 事务 锁 索引 查询 结构化 非结构化 关系型 键值
图数据库 时序数据库 搜索引擎 推荐系统 广告 排序 召回 粗排 精排 重排 特征 样本 标签 损失 梯度 收敛
过拟合 正则化 交叉验证 数据增强 迁移学习 预训练 自监督 对齐 隐私 联邦学习 同态加密 差分隐私
""".split()

OFFICE_STRONG = """
会议 纪要 会议纪要 文档 报告 计划 项目 需求 进度 任务 团队 部门 绩效 考核 预算 报销 审批 流程 方案
总结 汇报 述职 排期 迭代 上线 发布 回滚 联调 原型 评审 复盘 里程碑 交付 验收 合同 客户 销售 运营
市场 产品 研发 招聘 面试 入职 离职 培训 考勤 请假 加班 调休 工资 薪资 福利 办公 邮件 通知 公告
简报 周报 月报 季报 年报 表格 幻灯片 演示 立项 结项 甘特图 看板 站会 周会 月会 例会 议程 跟进
沟通 协调 协作 分工 负责人 对接 闭环 沉淀 赋能 抓手 落地 打法 策略 规划 调研 预测 文档化 标准化
流程化 自动化 提效 降本 增效 排班 值班 出差 差旅 发票 付款 请款 采购 供应商 物流 仓储 库存 订单
发货 退货 售后 客服 工单 投诉 满意度 转化 留存 拉新 促活 渠道 投放 曝光 点击 转化率 客单价 复购
私域 公域 品牌 宣传 推广 营销 策划 关键结果 面谈 晋升 调薪 期权 股权 激励 年终奖 十三薪 工资条
社保 公积金 劳动合同 试用期 转正 交接 背调 简历 笔试 群面 终面 职级 岗位 编制 组织架构 团建 年会
下午茶 加班餐 弹性 远程 居家 打卡 钉钉 飞书 企业微信 日历 待办 清单 备忘录 笔记 知识库 协作文档
在线表格 思维导图 流程图 原型图 技术评审 代码评审 上线评审 灰度发布 回滚预案 应急预案 故障 事故
交接班 工作日报 工作周报 工作总结 工作计划 项目计划 项目进度 项目需求 需求文档 需求评审 产品设计
交互设计 视觉设计 研发流程 测试计划 测试用例 发布流程 验收标准 验收报告 项目复盘 绩效评估 绩效考核
绩效管理 目标管理 时间管理 任务分配 任务拆解 资源分配 预算管理 费用报销 差旅报销 采购流程 合同管理
客户管理 销售管理 运营管理 市场调研 竞品分析 数据分析 报表分析 会议记录 会议通知 会议议程 会议材料
汇报材料 述职报告 年度总结 季度总结 月度总结 周报模板 日报模板 文档管理 知识管理 协同办公 远程办公
移动办公 无纸化 电子签 电子合同 电子发票 在线会议 视频会议 电话会议 语音会议 纪要模板 待办事项
任务清单 项目立项 项目验收 请假申请 报销单 风险预案 风险控制 项目风险 项目预算 项目排期 项目交付
客户成功 客户服务 售后服务 销售业绩 业绩考核 销售目标 销售计划 市场推广 品牌推广 活动策划 活动执行
新媒体运营 内容运营 用户运营 产品运营 社群运营 渠道运营 数据运营 增长运营 用户增长 拉新留存
""".split()

OFFICE_MEDIUM = """
工作 职业 职场 商务 业务 事务 管理 安排 执行 落实 负责 完成 推进 协调 组织 岗位 团队 客户 项目
产品 服务 流程 制度 规范 表格 文件 资料 信息 数据 统计 报表 记录 通知 公告 申请 审批 签字 盖章 归档
备案 考核 评估 计划 方案 报告 总结 会议 培训 招聘 面试 薪资 绩效 预算 费用 报销 采购 合同 发票 付款
交付 验收 进度 排期 上线 发布 迭代 需求 设计 评审 复盘 风险 销售 运营 市场 品牌 推广 营销 渠道
转化 留存 支持 协同 办公 远程 值班 出差 加班 请假 考勤 入职 离职 转正 晋升 调薪 薪酬 奖金 补贴
考勤表 工资单 采购单 订单号 财务 人事 行政 后勤 前台 助理 秘书 经理 主管 总监 领导 同事 下属
""".split()

HOT_STRONG = """
内卷 躺平 破防 显眼包 搭子 情绪价值 边界感 松弛感 沉浸式 氛围感 天花板 内耗 社恐 社牛 元宇宙
数字人 直播 带货 种草 拔草 破圈 出圈 复盘 闭环 对齐 抓手 赋能 落地 打法 心智 流量 网红 博主
粉丝 弹幕 刷屏 热搜 点赞 评论 转发 关注 私信 群聊 朋友圈 短视频 表情包 吐槽 搞笑 沙雕 离谱 无语
摆烂 摸鱼 打工人 干饭人 白嫖 吃瓜 塌房 官宣 恋爱脑 渣男 渣女 社死 特种兵 显眼 多巴胺 美拉德
治愈 萌宠 撸猫 吸猫 铲屎官 二次元 三次元 谷子 吧唧 痛包 漫展 国风 汉服 新中式 围炉煮茶 露营 飞盘
骑行 徒步 马拉松 城市漫步 打卡 网红店 探店 避雷 平价 平替 智商税 冤种 大冤种 小趴菜 考研 考公
上岸 卷王 毕业 电子榨菜 嘴替 吗喽 水灵灵 偷感 生成式 大模型 智能体 具身智能 低空经济 新质生产力
多模态 算法推荐 直播带货 流量密码 直播电商 跨境电商 谷子经济 首发经济 银发经济 冰雪经济 数字经济
平台经济 共享经济 夜间经济 体验经济 粉丝经济 颜值经济 懒人经济 宅经济 陪伴经济 情绪消费 性价比
质价比 社交货币 精神内耗 钝感力 配得感 仪式感 高级感 少女感 少年感 破碎感 宿命感 故事感 电影感
时尚 穿搭 美妆 护肤 测评 开箱 好物 攻略 教程 避坑 指南 分享 日常 碎片 记录 旅行 美食 摄影 街拍
手账 插画 漫画 动画 游戏 电竞 主机 手游 网游 抽卡 氪金 开黑 上分 段位 皮肤 赛季 版本 更新 补丁
联机 单机 剧情 副本 公会 队友 对手 高手 大神 菜鸟 萌新 大佬 小白 饭搭子 旅游搭子 运动搭子
学习搭子 上班搭子 咖啡搭子 宠物搭子 早八人 尾款人 干饭魂 打工人 小镇做题家 凡尔赛 柠檬精 酸了
爷青回 爷青结 绝绝子 无语子 真香 打脸 反转 瓜田 瓜主 吃瓜群众 爆火 顶流 热度 话题 播放量 收视率
票房 口碑 评分 安利 避雷 踩雷 入坑 出坑 回坑 云玩家 云旅游 云吸猫 电子宠物 下饭剧 神曲 洗脑 魔性
上头 下头 抓马 社交恐惧 社交牛逼症 佛系 划水 早八 尾款 应届生 往届生 复读 考编 教资 雅思 托福 留学
保研 论文 查重 答辩 校招 社招 实习 秋招 春招 入职 离职 跳槽 转行 副业 兼职 自由职业 数字游民 远程办公
居家办公 弹性工作 年终奖 加班 冲浪 网上冲浪 打脸 真香 酸了 慕了 暖心 治愈系 可爱 萌化 宝藏 宝藏店铺
打卡地 出片 氛围 松弛 情绪稳定 多巴胺穿搭 美拉德风 薄荷曼波 新中式穿搭 旗袍 盘扣 穷游 穷鬼套餐 团购
拼单 中视频 长视频 微短剧 短剧 素人 达人 创作者 内容 标题党 封面 剪辑 运镜 转场 滤镜 特效 字幕 配音
主播 打赏 礼物 连线 连麦 上链接 秒杀 抢购 预售 定金 尾款 满减 优惠券 折扣 促销 双十一 双十二 年货节
""".split()

HOT_MEDIUM = """
社交 网络 视频 直播 短视频 游戏 电竞 动漫 漫画 追星 饭圈 粉丝 网红 博主 主播 弹幕 评论 分享 打卡
探店 旅行 旅游 美食 穿搭 时尚 美妆 护肤 健身 露营 骑行 徒步 摄影 街拍 电影 音乐 综艺 电视剧 剧情
角色 手游 端游 网游 主机 版本 更新 赛季 皮肤 抽卡 氪金 开黑 上分 段位 玩家 高手 大神 菜鸟 萌新 大佬
收藏 点赞 转发 关注 私信 群聊 朋友圈 微博 抖音 快手 小红书 哔哩哔哩 视频号 公众号 表情包 热搜 榜单
话题 挑战 记录 日常 碎片 治愈 萌宠 宠物 猫咪 狗狗 好物 测评 开箱 攻略 教程 避坑 指南 种草 拔草 平替
平价 性价比 省钱 发型 香水 包包 鞋子 服饰 家居 装修 收纳 清洁 育儿 母婴 孕产 养生 健康 减肥 瑜伽
跑步 马拉松 自驾 民宿 酒店 机票 高铁 周末 假期 春节 国庆 中秋 端午 春节档 暑期档 票房 电视剧 综艺
演唱会 音乐节 展览 博物馆 漫展 动漫 小说 网文 追剧 追番 甜宠 悬疑 科幻 古装 仙侠 武侠 都市 言情 选秀
偶像 团体 应援 打榜 超话 官宣 恋情 分手 结婚 离婚 塌房 吃瓜 爆料 狗仔 热搜 头条 刷屏 爆火 出圈
破圈 顶流 流量 热度 播放量 收视率 票房 评分 口碑 安利 踩雷 入坑 氪金 白嫖 电子宠物 神曲 洗脑 魔性
上头 下头 尴尬 无语 离谱 抓马 社死 社牛 社恐 拖延症 强迫症 内卷 躺平 摆烂 摸鱼 划水 佛系 打工人
干饭人 早八人 尾款人 考研 考公 上岸 复读 考编 教资 雅思 托福 留学 保研 论文 查重 答辩 毕业 校招 社招
实习 秋招 春招 入职 离职 跳槽 转行 副业 兼职 自由职业 数字游民 远程办公 居家办公 弹性工作 工资 年终奖
绩效 加班 冲浪 真香 打脸 反转 柠檬 酸了 慕了 羡慕 暖心 可爱 萌化 宝藏 打卡地 出片 氛围感 松弛感
情绪价值 边界感 钝感力 配得感 仪式感 高级感 少女感 少年感 破碎感 宿命感 故事感 电影感 多巴胺 美拉德
新中式 国风 汉服 旗袍 盘扣 穷游 团购 拼单 直播带货 直播电商 跨境电商 短视频 微短剧 短剧 网红 素人
达人 博主 创作者 内容 流量密码 标题党 封面 剪辑 运镜 转场 滤镜 特效 字幕 配音 主播 打赏 礼物 连线
连麦 带货 上链接 秒杀 抢购 预售 定金 尾款 满减 优惠券 折扣 促销 双十一 双十二 年货节 开学季 毕业季
""".split()

HOT_DISCOVERY_STRONG = """
短视频 微短剧 直播带货 直播电商 跨境电商 网络购物 网上购物 移动支付 扫码支付 共享单车 共享充电宝
网约车 外卖平台 短视频平台 社交媒体 社交平台 网络社交 网上冲浪 网络流量 标题党 封面党 弹幕视频
种草视频 开箱视频 测评视频 攻略视频 探店视频 旅行攻略 旅游攻略 美食攻略 摄影技巧 穿搭技巧 美妆教程
护肤教程 健身教程 考研攻略 考公攻略 留学攻略 面试技巧 简历模板 应届生求职 校园招聘 社会招聘
实习招聘 远程办公 居家办公 弹性工作 数字游民 自由职业 副业兼职 论文查重 毕业论文 毕业季 开学季
网络游戏 手机游戏 单机游戏 电脑游戏 网页游戏 游戏攻略 游戏补丁 视频教程 视频直播 网络直播 手机直播
网络视频 直播平台 电子榨菜 下饭剧 电子宠物 云玩家 云旅游 云吸猫 剧本杀 密室逃脱 潮玩 漫展 汉服
新中式 国风 二次元 三次元 追剧 追番 演唱会 音乐节 春节档 暑期档 收视率 播放量 热搜 榜单 博主 网红
主播 素人 达人 创作者 情绪价值 松弛感 边界感 仪式感 氛围感 显眼包 饭搭子 旅游搭子 运动搭子 学习搭子
上班搭子 咖啡搭子 宠物搭子 早八人 尾款人 打工人 干饭人 干饭魂 小镇做题家 凡尔赛 柠檬精 爷青回 爷青结
绝绝子 无语子 真香 打脸 吃瓜群众 恋爱脑 社死 社交恐惧 社交牛逼症 特种兵旅游 特种兵式 城市漫步 围炉煮茶
穷鬼套餐 多巴胺穿搭 美拉德风 新中式穿搭 薄荷曼波 数字人 元宇宙 大模型 生成式 智能体 具身智能 低空经济
新质生产力 银发经济 谷子经济 首发经济 冰雪经济 数字经济 平台经济 共享经济 夜间经济 体验经济 粉丝经济
颜值经济 懒人经济 宅经济 陪伴经济 情绪消费 质价比 社交货币 精神内耗 钝感力 配得感 高级感 少女感 少年感
破碎感 宿命感 故事感 电影感 多巴胺 美拉德 手办 谷子 吧唧 痛包 盲盒 脱口秀 相声 小品 网剧 短剧 微短剧
""".split()

HOT_DISCOVERY_MEDIUM = """
考研 考公 考编 留学 保研 校招 社招 实习 秋招 春招 跳槽 转行 副业 兼职 简历 面试 笔试 答辩 穿搭
美妆 护肤 测评 开箱 好物 探店 打卡 旅行 旅游 自驾 露营 骑行 徒步 马拉松 飞盘 摄影 街拍 美食 咖啡
奶茶 烘焙 宠物 猫咪 狗狗 萌宠 装修 家居 收纳 数码 手机 电脑 游戏 手游 端游 电竞 开黑 抽卡 氪金
单机 动漫 综艺 追剧 追番 汉服 国风 电影 电视剧 小说 网文 漫画 动画 表情包 朋友圈 微信 微博
抖音 快手 小红书 视频号 公众号 弹幕 热搜 榜单 博主 网红 主播 达人 健身 瑜伽 跑步 减肥 养生 育儿
母婴 民宿 酒店 机票 高铁 周末 假期 直播 网购 团购 拼单 秒杀 抢购 优惠券 满减
摆烂 摸鱼 内卷 躺平 破防 社恐 社牛 社死 吃瓜 塌房 官宣 神曲 洗脑 魔性 上头 下头 抓马 离谱 沙雕
种草 拔草 破圈 出圈 安利 踩雷 入坑 出坑 回坑 白嫖 脱口秀 相声 小品
""".split()

LEGAL_STRONG = """
法律 法院 法官 律师 合同 协议 诉讼 仲裁 裁决 判决 起诉 辩护 证据 罪名 刑法 民法 商法 宪法 行政法
赔偿 侵权 违约 专利 商标 著作权 公证 继承 婚姻 收养 监护 抵押 质押 担保 债权 债务 条例 法规 规章
司法 合规 监管 刑罚 拘留 逮捕 取保候审 缓刑 减刑 假释 犯罪 嫌疑 受害 管辖 上诉 再审 执行 查封 冻结
拍卖 破产 清算 重组 立法 执法 守法 普法 法治 法制 法典 条款 条文 签署 履行 解除 撤销 无效 效力
期限 时效 责任 义务 权利 权益 纠纷 调解 和解 补偿 罚金 罚款 没收 追缴 抄袭 盗版 保密 竞业 劳动
雇佣 工伤 社保 抚养 赡养 离婚 财产 分割 遗嘱 遗产 信托 鉴定 勘验 庭审 陪审 检察 公安 警察 监狱
引渡 条约 国际法 涉外 海商 保险 票据 证券 期货 银行 招标 投标 采购 承包 租赁 买卖 借款 赠与 委托
代理 居间 行纪 合伙 公司 股东 董事 监事 章程 注册资本 股权 转让 增资 减资 解散 注销 登记 备案
许可 审批 处罚 强制 复议 申诉 信访 国家赔偿 知识产权 民法典 劳动合同 租赁合同 买卖合同 保密协议
竞业限制 商标注册 专利申请 侵权责任 违约责任 不可抗力 争议解决 仲裁委员会 合规审查 数据合规 个人信息
法律意见书 版权 专利权 商标权 肖像权 隐私权 名誉权 继承权 监护权 抚养权 赡养义务 劳动法 合同法
物权法 侵权法 知识产权法 民事 刑事 行政诉讼 民事诉讼 刑事诉讼 仲裁协议 调解协议 和解协议 补充协议
保密条款 竞业协议 劳动合同法 社会保险法 公司法 破产法 证券法 银行法 税法 宪法修正案 行政法规
地方性法规 部门规章 司法解释 指导案例 判例 案例 法条 法理 法学家 律师费 诉讼费 保全 财产保全 强制执行
失信 被执行人 限制高消费 失信被执行人 刑事责任 民事责任 行政责任 连带责任 过错责任 无过错责任
举证 举证责任 质证 证人 证言 鉴定结论 勘验笔录 庭审笔录 判决书 裁定书 调解书 起诉状 答辩状 上诉状
""".split()

LEGAL_MEDIUM = """
法 律 权 责 罪 刑 诉 讼 裁 判 审 检 警 狱 约 契 债 税 章 条例 规定 办法 制度 监督 规范 合规 监管
审批 许可 备案 登记 申请 审查 调查 取证 证据 程序 流程 期限 时效 责任 义务 权利 权益 纠纷 争议
赔偿 补偿 处罚 制裁 强制 执行 履行 解除 撤销 无效 生效 签署 协议 合同 条款 文书 诉讼 仲裁 调解
""".split()

FINANCE_STRONG = """
金融 银行 贷款 存款 利率 汇率 股票 证券 基金 债券 期货 期权 外汇 投资 融资 融券 理财 保险 信托
支付 结算 清算 资本 资产 负债 收益 利润 营收 财务 会计 审计 税务 税收 预算 成本 费用 现金 流动
净值 市值 估值 市盈率 市净率 股息 分红 股东 股权 上市 招股 并购 收购 风投 创投 私募 公募 杠杆
做空 做多 套利 对冲 衍生品 通胀 通货 紧缩 货币政策 财政 国债 地方债 信用 征信 抵押 担保 仓位
止损 复利 年金 养老 社保 公积金 利息 本金 还款 逾期 坏账 拨备 准备金 流动性 头寸 拆借 同业 回购
逆回购 票据 信用证 保函 汇兑 结汇 售汇 跨境 离岸 在岸 升值 贬值 加息 降息 降准 公开市场 央行
商业银行 政策性 信用社 券商 投行 经纪 自营 资管 通道 嵌套 穿透 注册制 科创板 创业板 主板 北交所
新三板 沪深 港股 美股 熊市 牛市 震荡 反弹 回调 盘整 突破 支撑 压力 成交量 换手率 涨停 跌停 龙虎榜
北向资金 融资余额 平仓 爆仓 交割 基差 升水 贴水 套保 远期 掉期 互换 场外 场内 货币基金 指数基金
混合基金 股票型 债券型 收益率 年化 夏普 回撤 波动率 风险 评级 违约 信用债 利率债 可转债 城投债
专项债 财政赤字 增值税 所得税 个税 企业所得税 印花税 关税 消费税 房产税 土地出让 财政收入 财政支出
转移支付 医保 养老基金 企业年金 商业保险 重疾险 寿险 财险 车险 理赔 保单 保费 精算 定期存款 活期存款
年化收益 风险评级 资产配置 分散投资 数字人民币 资产负债表 利润表 现金流量表 融资融券 市盈率 净值型
理财产品 银行理财 净值化 资产证券化 基础设施 公募基金 私募基金 风险投资 天使投资 首次公开募股
""".split()

FINANCE_MEDIUM = """
金融 银行 贷款 存款 利率 汇率 股票 证券 基金 债券 期货 期权 外汇 投资 融资 理财 保险 信托 支付
结算 清算 资本 资产 负债 收益 利润 营收 财务 会计 审计 税务 税收 预算 成本 费用 现金 流动 净值
市值 估值 股息 分红 股东 股权 上市 并购 收购 杠杆 做空 做多 套利 对冲 通胀 财政 国债 信用 征信
抵押 担保 仓位 止损 利息 本金 还款 逾期 坏账 准备金 流动性 拆借 同业 回购 票据 汇兑 跨境 加息 降息
降准 央行 券商 投行 经纪 自营 资管 注册制 科创板 创业板 港股 美股 熊市 牛市 成交量 涨停 跌停
平仓 交割 基差 基金 收益率 风险 评级 违约 增值税 所得税 关税 消费税 医保 理赔 保单 保费 股份
""".split()

# Words that commonly match a single weak character but are not useful in the pack.
STOPWORDS = {
    "office": set("""
    有关部门 有限责任公司 市场经济 宏观调控 新农村 有关部门 工作人员 工作时间 经济技术 市场机制
     """.split()),
    "legal": set("""
    方法 看法 说法 做法 想法 办法 用法 写法 读法 经过 经济 经营 经常 经验 经理 传统 传播 宣传 继承
     """.split()),
    "finance": set("""
    发展 部门 政府 经济 服务 公司 实现 市场 评论 支持 机构 能力 资源 计划 系统 分享 产品 网络 提升
    报告 产业 执行 行业 需求 调整 方案 委员会 集团 利益 主席 经营 统计 时代 力度 收入 生态 购买
    机会 近年来 推出 规范 价值 国务院 出台 数量 民生 改革 落实 推进 建设 管理 水平 质量
     """.split()),
    "hot": set("""
    评论 分享 游戏 朋友 记录 关注 更新 版本 时尚 更新时间 皮肤 优化 毕业生 毕业 兄弟 动画 主机
    旅行社 摄影 高手
     """.split()),
    "medical": set("""
    一次性 部位 恢复 意识 接触 敏感 缓解 预防 损害 检查 检测 监测 应急 康复 营养 流行 高压 扩张
     """.split()),
}


HOT_CORE_STRONG = """
内卷 躺平 破防 显眼包 搭子 情绪价值 边界感 松弛感 沉浸式 氛围感 天花板 内耗 社恐 社牛 元宇宙 数字人
直播带货 种草 拔草 破圈 出圈 复盘 闭环 对齐 抓手 赋能 落地 打法 心智 流量密码 直播电商 跨境电商
谷子经济 首发经济 银发经济 冰雪经济 数字经济 平台经济 共享经济 夜间经济 体验经济 粉丝经济 颜值经济
懒人经济 宅经济 陪伴经济 情绪消费 性价比 质价比 社交货币 精神内耗 钝感力 配得感 仪式感 高级感
少女感 少年感 破碎感 宿命感 故事感 电影感 多巴胺 美拉德 薄荷曼波 新中式 国风 汉服 旗袍 盘扣
围炉煮茶 特种兵式 特种兵旅游 特种兵 城市漫步 穷游 穷鬼套餐 饭搭子 旅游搭子 运动搭子 学习搭子
上班搭子 咖啡搭子 宠物搭子 早八人 尾款人 干饭人 打工人 干饭魂 小镇做题家 凡尔赛 柠檬精 酸了
爷青回 爷青结 绝绝子 无语子 真香 打脸 反转 吃瓜群众 瓜田 瓜主 吃瓜 塌房 官宣 恋爱脑 社死
社交恐惧 社交牛逼症 摆烂 摸鱼 划水 电子榨菜 嘴替 吗喽 水灵灵 偷感 上头 下头 抓马 离谱 沙雕
电子宠物 云玩家 云旅游 云吸猫 下饭剧 神曲 洗脑 魔性 微短剧 短剧 中视频 长视频 短视频 直播
网红店 打卡地 出片 宝藏店铺 多巴胺穿搭 美拉德风 新中式穿搭 白嫖 安利 避雷 踩雷 入坑 出坑 回坑
氪金 抽卡 开黑 上分 段位 赛季 皮肤 游戏攻略 游戏补丁 视频教程 论文查重 毕业论文 网络游戏 单机游戏
手机游戏 视频直播 网络直播 网络购物 网上购物 网络支付 移动支付 扫码支付 共享单车 共享充电 共享充电宝
外卖平台 外卖小哥 快递小哥 网约车 短视频平台 社交媒体 社交平台 网络社交 网上冲浪 网络流量 标题党
封面党 剪辑技巧 转场特效 滤镜特效 弹幕视频 种草视频 开箱视频 测评视频 攻略视频 探店视频 旅行攻略
旅游攻略 美食攻略 摄影技巧 穿搭技巧 美妆教程 护肤教程 健身教程 考研攻略 考公攻略 留学攻略 面试技巧
简历模板 应届生求职 校园招聘 社会招聘 实习招聘 远程办公 居家办公 数字游民 自由职业 副业兼职
""".split()

BANNED_SUBSTRINGS = {
    "office": (
        "政府", "行政", "禁毒", "司法", "县委", "省委", "国务院", "县级", "县级以上", "宣传资料",
        "人民法院", "检察院", "公安局", "税务局", "工商局", "管理局", "相关部门", "有关部门",
        "教育工作", "行政审批", "教育行政", "职业病", "信访", "廉政", "党建", "党员", "党政",
        "彩票", "赌博", "色情", "性需求", "伤害", "游戏", "遵义会议", "十一五", "十二五", "十三五",
        "十四五", "十五大", "十六大", "十七大", "十八大", "十九大", "二十大", "中全会", "党代会",
        "计划免疫", "生理需求", "邻居",
    ),
    "legal": (
        "研究", "新编", "教材", "教程", "案例选", "案例集", "论文集", "学报", "期刊", "杂志",
        "出版社", "大学", "学院", "函授", "辅导", "真题", "大纲", "导读", "释义", "问答", "手册",
        "全书", "词典", "辞典", "百科", "概论", "导论", "讲义", "读本", "文集", "汇编", "资料选",
        "前沿", "制度史", "思想史", "学说", "浅析", "初探", "探讨", "观点", "简析", "解析", "评析",
        "我公司", "本公司", "该公司", "犯罪现场", "云法律", "司法信息技术",
        "债务为由", "合同战术", "法律帝国", "法院志", "法制浙江", "协议工", "强制卸货",
    ),
    "finance": (
        "突破了", "了解", "称为", "叫做", "意味着", "表示", "认为", "指出", "报道",
        "资产阶级", "资本主义", "保险套", "保险丝", "保险箱", "保险刀", "保险盒", "保险门",
        "保险节", "保险信封", "保险锁", "保险膜", "保险柜", "抢银行", "抢劫银行", "会计学院",
        "越秀投资", "中纺投资", "博盈投资", "信达资产", "保利达资产", "证券市场周刊",
        "信达证券", "安信信托", "大有期货", "五矿证券", "保险杠", "投保险", "保险销",
    ),
    "hot": (
        "犯罪", "色情", "赌博", "毒品", "自杀", "死亡", "暴力", "恐怖", "政治", "共产党", "法轮",
        "皮肤", "成人", "情色", "香艳", "三级电影", "三级片", "黄色电影", "裸聊", "约炮", "避雷针",
        "避雷器", "凡尔赛宫", "卡姆", "送达人", "沙雕节",
    ),
    "medical": ("周一岳", "高永文", "陈建仁", "王正敏", "叶天士", "王士雄", "大长今"),
    "tech": (),
}

BAD_START = (
    "的", "了", "着", "过", "吗", "呢", "吧", "啊", "呀", "哦", "嗯", "我", "你", "他", "她", "它",
    "这", "那", "哪", "谁", "啥", "某", "该", "此", "其", "之", "而", "但", "或", "及", "与", "和",
    "被", "把", "将", "给", "让", "使", "就", "也", "都", "很", "太", "已", "正", "又", "才", "刚",
    "在", "向", "从", "到", "为", "以", "于", "所", "等", "每", "各", "再", "还", "只", "不", "没",
    "别", "一", "有关", "相关", "所有", "任何", "其他", "其它", "某些", "各种", "各自", "彼此",
    "我们", "你们", "他们", "这个", "那个", "这些", "那些", "我国", "本国", "一个", "一种", "一些",
    "一样", "一起", "一直", "做", "搞", "弄", "本", "据", "并", "经常", "上述", "如下", "以下",
    "以上", "下列", "是否", "更", "能",
)
BAD_END = (
    "的", "了", "着", "过", "吗", "呢", "吧", "啊", "呀", "哦", "嗯", "我", "你", "他", "她", "它",
    "们", "这", "那", "哪", "谁", "啥", "某", "该", "此", "其", "之", "而", "但", "或", "及", "与",
    "和", "就", "也", "都", "很", "太", "已", "正", "又", "才", "刚", "还", "只", "再", "给", "让",
    "使", "把", "被", "将", "等", "每", "各", "个", "在",
)
BAD_END_LEN3 = ("内", "中", "上", "下", "里", "外", "前", "后")
FUNCTION_SUBSTRINGS = (
    "不能", "不会", "没有", "无法", "可以", "可能", "应该", "需要", "已经", "正在", "以及", "或者",
    "但是", "因为", "所以", "如果", "虽然", "然而", "并且", "而且", "还是", "就是", "不是", "只是",
    "只有", "只要", "无论", "不管", "除了", "关于", "对于", "由于", "为了", "通过", "根据", "按照",
    "依照", "经过", "随着", "应当", "中的", "之一",
)
RIME_VERB_START = (
    "加强", "提高", "促进", "推动", "推进", "落实", "实现", "达到", "保持", "采取", "采用", "运用",
    "利用", "参加", "参与", "接受", "提供", "给予", "获得", "取得", "造成", "导致", "引起", "产生",
    "形成", "组成", "包括", "包含", "涉及", "存在", "出现", "发生", "进行", "开展", "完成", "做好",
    "搞好", "坚持", "完善", "建立", "健全", "签", "买", "卖", "看", "听", "吃", "喝", "穿", "戴",
    "提出", "研究", "点击", "填写", "诱发", "尊重", "履行", "减少", "扩大", "增加", "降低", "加大",
    "加快", "解决", "失去", "取消",
)
EXTRA_BANNED = {
    "office": (
        "大学", "学院", "中学", "小学", "医院", "银行", "证券", "期货", "基金", "保险", "楼盘",
        "小区", "花园", "酒店", "宾馆", "饭店", "餐厅", "超市", "商场", "专卖店", "旗舰店",
        "有限公司", "股份公司",
    ),
    "legal": (),
    "finance": (),
    "hot": (),
    "medical": (),
    "tech": (),
}
ORG_ALLOW = set("""
公司 有限公司 有限责任公司 股份有限公司 上市公司 母公司 子公司 分公司 总公司 集团公司 跨国公司
国有企业 外资企业 合资企业 独资企业 合伙企业 保险公司 证券公司 投资公司 信托公司 基金公司
租赁公司 财务公司 房地产公司 物业公司 咨询公司 担保公司 资产管理公司 金融控股公司 贷款公司
小额贷款公司 投资银行 商业银行 中央银行 政策性银行 世界银行 中国人民银行 国有银行 民营银行
外资银行 城市商业银行 农村商业银行 农村合作银行 城市合作银行 储蓄银行 开发银行 国家开发银行
农业发展银行 进出口银行 网上银行 电子银行 手机银行 网络银行 自助银行 信用社 农村信用社
城市信用社 基金 货币基金 指数基金 混合基金 股票基金 债券基金 私募基金 公募基金 养老基金
保险基金 证券投资基金 货币市场基金 产业基金 风险基金 投资基金 母基金 子基金 集团 企业集团
证券 期货 信托 创投 银行 保险 社会保险 商业保险 医疗保险 养老保险 失业保险 工伤保险 生育保险
财产保险 人身保险 人寿保险 健康保险 汽车保险 车辆保险 家庭财产保险 责任保险 信用保险 出口信用保险
农业保险 工程保险 船舶保险 货物运输保险 运输保险 海上保险 补充医疗保险 大病保险 意外伤害保险
意外保险 旅游保险 教育保险 再保险 原保险
""".split())


def specific_org_block(word: str, domain: str) -> bool:
    if domain in ("legal", "finance", "office"):
        for suffix in ("公司", "银行", "基金", "集团", "证券", "期货", "信托", "创投", "保险"):
            if word.endswith(suffix) and word not in ORG_ALLOW:
                return True
    return False


def is_blocked(word: str, domain: str) -> bool:
    if word in STOPWORDS.get(domain, set()):
        return True
    if "了" in word or "的" in word:
        return True
    if any(part in word for part in BANNED_SUBSTRINGS.get(domain, ())):
        return True
    if domain == "office" and word.endswith(("局", "法", "条例", "规定", "办法")):
        return True
    return False


def word_filter(word: str, domain: str, curated: bool = False, rime: bool = False) -> bool:
    if not (2 <= len(word) <= 6):
        return False
    if is_blocked(word, domain):
        return False
    if curated:
        return True
    if any(part in word for part in EXTRA_BANNED.get(domain, ())):
        return False
    if word.startswith(BAD_START) or word.endswith(BAD_END):
        return False
    if len(word) >= 3 and word.endswith(BAD_END_LEN3):
        return False
    if any(part in word for part in FUNCTION_SUBSTRINGS):
        return False
    if rime and word.startswith(RIME_VERB_START):
        return False
    if domain == "office":
        if len(word) >= 5 and word.endswith("市场"):
            return False
        if len(word) >= 4 and word.endswith("公司"):
            return False
        if len(word) >= 3 and word.endswith(("负责", "性")):
            return False
    if specific_org_block(word, domain):
        return False
    if domain == "legal" and (word.startswith("论") or (len(word) >= 3 and word.endswith("论"))):
        return False
    if domain == "finance" and len(word) <= 3 and word.endswith("市场"):
        return False
    if domain == "finance" and len(word) >= 4 and word.startswith("基金"):
        return False
    return True


def boundary_stats(word: str, index: dict[str, int]) -> tuple[float, int, int, int, bool]:
    matched: dict[str, int] = {}
    length = len(word)
    for start in range(length):
        for end in range(start + 1, min(length, start + 8) + 1):
            if start == 0 or end == length:
                piece = word[start:end]
                weight = index.get(piece)
                if weight is not None and weight > matched.get(piece, 0):
                    matched[piece] = weight
    if not matched:
        return 0.0, 0, 0, 0, False
    weights = sorted(matched.values(), reverse=True)
    max_w = weights[0]
    score = float(max_w) + 0.5 * sum(weights[1:])
    strong_count = sum(1 for weight in weights if weight >= 10)
    long_strong = any(len(piece) >= 3 and weight >= 10 for piece, weight in matched.items())
    return score, max_w, len(weights), strong_count, long_strong


def collect_curated(resolver: "PinyinResolver", domain: str, *lists: list[str]) -> list[tuple[str, str]]:
    out: list[tuple[str, str]] = []
    seen: set[str] = set()
    for words in lists:
        for word in words:
            if word in seen:
                continue
            seen.add(word)
            if not word_filter(word, domain, curated=True):
                continue
            syllables = resolver.resolve(word)
            if syllables:
                out.append((word, syllables))
    return out


def parse_seed_rows(name: str, valid: set[str]) -> tuple[list[tuple[str, str, int]], dict[str, str]]:
    rows, headers = read_seeds(name)
    cleaned = []
    seen = set()
    for word, syllables, freq in rows:
        if not (2 <= len(word) <= 8) or not HAN_RE.match(word):
            continue
        parts = syllables.split()
        if word in seen or len(parts) != len(word) or any(part not in valid for part in parts):
            continue
        seen.add(word)
        cleaned.append((word, syllables, freq))
    return cleaned, headers


def assign_freqs(rows: list[tuple[str, str, int]], start: int, target: int, high: int, low: int) -> list[tuple[str, str, int]]:
    out = []
    for idx, (word, syllables) in enumerate(rows):
        if len(rows) <= 1:
            freq = high
        else:
            freq = high - ((high - low) * idx) // max(len(rows) - 1, 1)
        out.append((word, syllables, max(freq, low)))
    return out


def build_from_pool(
    name: str,
    seeds: list[tuple[str, str, int]],
    seed_headers: dict[str, str],
    pool: list[tuple[str, str, float]],
    builtin_target: int,
    extended_target: int,
    used_words: set[str],
    builtin_range: tuple[int, int],
    extended_range: tuple[int, int],
    builtin_id: str | None = None,
    extended_id: str | None = None,
) -> tuple[list[tuple[str, str, int]], list[tuple[str, str, int]]]:
    seed_words = {word for word, _, _ in seeds}
    pool_clean = []
    seen_pool = set()
    for word, syllables, score in pool:
        if word in seen_pool:
            continue
        seen_pool.add(word)
        if word in seed_words:
            continue
        if word in used_words:
            continue
        pool_clean.append((word, syllables, score))
    # Built-in: seeds first, then highest scoring pool rows.
    builtin_rows = [(word, syllables, freq) for word, syllables, freq in seeds]
    taken: set[str] = set(seed_words)
    remaining = builtin_target - len(builtin_rows)
    for word, syllables, _ in pool_clean:
        if remaining <= 0:
            break
        if word in taken:
            continue
        taken.add(word)
        builtin_rows.append((word, syllables, 0))
        remaining -= 1
    generated = builtin_rows[len(seeds):]
    filled = assign_freqs(
        [(word, syllables) for word, syllables, _ in generated],
        0,
        len(generated),
        builtin_range[0],
        builtin_range[1],
    )
    builtin_rows = builtin_rows[: len(seeds)] + filled
    used_words.update(word for word, _, _ in builtin_rows if word not in seed_words)

    # Extended: includes the built-in rows plus additional lower-priority rows.
    extended_map = {word: (syllables, freq) for word, syllables, freq in builtin_rows}
    extended_rows = [(word, syllables, freq) for word, syllables, freq in builtin_rows]
    ext_added: list[tuple[str, str]] = []
    for word, syllables, _ in pool_clean:
        if len(extended_rows) + len(ext_added) >= extended_target:
            break
        if word in extended_map:
            continue
        extended_map[word] = (syllables, 0)
        ext_added.append((word, syllables))
    filled_ext = assign_freqs(ext_added, 0, len(ext_added), extended_range[0], extended_range[1])
    for word, syllables, freq in filled_ext:
        extended_rows.append((word, syllables, freq))
    # Make sure seeds keep original frequency in extended and are in original order.
    extended_rows_by_word = {word: (syllables, freq) for word, syllables, freq in extended_rows}
    for word, syllables, freq in seeds:
        extended_rows_by_word[word] = (syllables, freq)
    ordered_ext = []
    seen_ext = set()
    for word, syllables, freq in seeded_order(seeds, extended_rows):
        if word in seen_ext or word not in extended_rows_by_word:
            continue
        seen_ext.add(word)
        ext_syllables, ext_freq = extended_rows_by_word[word]
        ordered_ext.append((word, ext_syllables, ext_freq))
    return builtin_rows, ordered_ext


def seeded_order(seeds: list[tuple[str, str, int]], rows: list[tuple[str, str, int]]):
    yield from seeds
    seen = {word for word, _, _ in seeds}
    for row in rows:
        if row[0] not in seen:
            seen.add(row[0])
            yield row


EXTENDED_NAMES = {
    "hot": ("hot_ext", "网络热词扩展包", "官方扩展离线词包：网络热词、流行语与生活方式词汇"),
    "names": ("names_ext", "姓名扩展包", "官方扩展离线词包：常见中文姓名组合"),
    "office": ("office_ext", "办公职场扩展包", "官方扩展离线词包：办公、项目管理与职场商务词汇"),
    "tech": ("tech_ext", "科技数码扩展包", "官方扩展离线词包：计算机、软件、网络与人工智能词汇"),
    "medical": ("medical_ext", "医疗术语扩展包", "官方扩展离线词包：临床、药品、检查与医疗专业术语"),
    "legal": ("legal_ext", "法律术语扩展包", "官方扩展离线词包：民商、刑事、诉讼与合规法律术语"),
    "finance": ("finance_ext", "金融术语扩展包", "官方扩展离线词包：银行、证券、基金、保险与财税术语"),
}

BUILTIN_NAMES = {
    "hot": ("hot", "网络热词", "常见网络热词、新词与社会热词"),
    "names": ("names", "常见姓名", "常见中文姓名与姓氏组合"),
    "office": ("office", "办公职场", "会议、项目、文档与职场商务常用词"),
    "tech": ("tech", "科技数码", "计算机、软件、网络与人工智能常用词"),
    "medical": ("medical", "医疗健康", "临床、药品、检查与医疗常用词"),
    "legal": ("legal", "法律合规", "民商、刑事、诉讼与合规常用词"),
    "finance": ("finance", "金融理财", "银行、证券、基金、保险与财税常用词"),
}


SURNAMES = """
王 李 张 刘 陈 杨 黄 赵 吴 周 徐 孙 马 朱 胡 郭 何 高 林 罗 郑 梁 谢 宋 唐 许 韩 冯 邓 曹
彭 曾 肖 田 董 袁 潘 于 蒋 蔡 余 杜 叶 程 苏 魏 吕 丁 任 沈 姚 卢 姜 崔 钟 谭 陆 汪 范 金
石 廖 贾 夏 韦 付 方 白 邹 孟 熊 秦 邱 江 尹 薛 闫 段 雷 侯 龙 史 陶 黎 贺 顾 毛 郝 龚 邵
万 钱 严 覃 武 戴 莫 孔 向 汤 常 康 赖 文 施 洪 龚 温 季 庄
欧阳 司马 诸葛 上官 东方 皇甫 慕容 尉迟 长孙 宇文 令狐 公孙 轩辕 端木 百里 呼延 独孤 南宫
西门 夏侯 万俟 澹台 公羊 赫连 拓跋 申屠 太史 闻人 钟离 宗政 濮阳 淳于 单于 太叔 公冶 仲孙
鲜于 闾丘 司徒 司空 东郭 南门 归海 羊舌 微生 梁丘 左丘 东门 第伍 万靳
""".split()

SURNAME_PINYIN_OVERRIDES = {
    "曾": "zeng", "单": "shan", "解": "xie", "仇": "qiu", "区": "ou", "盖": "ge", "查": "zha",
    "朴": "piao", "乐": "yue", "华": "hua", "任": "ren", "召": "shao", "尉迟": "yu chi",
    "万俟": "mo qi", "澹台": "tan tai", "单于": "chan yu", "长孙": "zhang sun",
    "乐正": "yue zheng", "宰父": "zai fu", "公羊": "gong yang", "秘": "bi", "傥": "tang",
}

GIVEN_NAMES = """
子涵 梓涵 一诺 欣怡 梓萱 诗涵 雨桐 浩然 宇轩 梓轩 欣妍 思涵 雨涵 佳怡 梦琪 可馨 语嫣 沐宸
奕辰 若曦 明轩 俊杰 嘉懿 煜祺 智宸 正豪 昊然 志泽 明杰 弘文 伟诚 修杰 子墨 致远 晨曦 思远
嘉怡 雅琪 静怡 雨欣 佳琪 诗琪 一鸣 子轩 煜城 宸熙 思琪 心怡 梦瑶 婉婷 欣雨 雨萱 梓琪 语桐
可欣 涵涵 晨晨 阳阳 乐乐 伟 芳 娜 敏 静 磊 洋 艳 勇 军 杰 涛 明 超 霞 平 刚 丽 强 磊 欣
""".split()


def build_names(
    valid: set[str],
    resolver: PinyinResolver,
    char_pinyin: dict[str, str],
    seeds: list[tuple[str, str, int]],
    builtin_target: int,
    extended_target: int,
    used_words: set[str],
) -> tuple[list[tuple[str, str, int]], list[tuple[str, str, int]]]:
    seed_words = {w for w, _, _ in seeds}
    # Add seed surnames/given names as explicit input for resolver fallback.
    generated: list[tuple[str, str]] = []
    seen = set(seed_words)

    def surname_pinyin(surname: str) -> str | None:
        override = SURNAME_PINYIN_OVERRIDES.get(surname)
        if override:
            parts = override.split()
            if len(parts) == len(surname) and all(p in valid for p in parts):
                return override
        if len(surname) == 1:
            char = char_pinyin.get(surname)
            if char and char in valid:
                return char
        return resolver.resolve(surname)

    def given_pinyin(given: str) -> str | None:
        # Prefer RIME phrase reading when available; otherwise pypinyin/char readings.
        hit = resolver.rime_words.get(given)
        if hit is not None:
            parts = hit[0].split()
            if len(parts) == len(given) and all(p in valid for p in parts):
                return hit[0]
        if _lazy_pinyin is not None:
            parts = []
            for item in _lazy_pinyin(given, errors="ignore"):
                norm = normalize_pinyin(item)
                if norm is None:
                    parts = []
                    break
                parts.extend(norm.split())
            if len(parts) == len(given) and all(p in valid for p in parts):
                return " ".join(parts)
        chars = [char_pinyin.get(ch) for ch in given]
        if all(c and c in valid for c in chars):
            return " ".join(chars)  # type: ignore[arg-type]
        return None

    surname_rows = []
    for surname in SURNAMES:
        sp = surname_pinyin(surname)
        if sp:
            surname_rows.append((surname, sp))
    given_rows = []
    for given in GIVEN_NAMES:
        gp = given_pinyin(given)
        if gp:
            given_rows.append((given, gp))

    for surname, sp in surname_rows:
        for given, gp in given_rows:
            word = surname + given
            syllables = sp + " " + gp
            if not (2 <= len(word) <= 8) or word in seen:
                continue
            if not HAN_RE.match(word):
                continue
            seen.add(word)
            generated.append((word, syllables))

    builtin_rows = [(w, s, f) for w, s, f in seeds]
    taken = set(seed_words)
    for word, syllables in generated:
        if len(builtin_rows) >= builtin_target:
            break
        if word in taken:
            continue
        taken.add(word)
        builtin_rows.append((word, syllables, 0))
    added = builtin_rows[len(seeds):]
    filled = assign_freqs([(w, s) for w, s, _ in added], 0, len(added), 60_000, 45_000)
    builtin_rows = builtin_rows[: len(seeds)] + filled
    used_words.update(w for w, _, _ in builtin_rows if w not in seed_words)

    extended_rows = [(w, s, f) for w, s, f in builtin_rows]
    ext_seen = {w for w, _, _ in extended_rows}
    extra = []
    for word, syllables in generated:
        if len(extended_rows) + len(extra) >= extended_target:
            break
        if word in ext_seen:
            continue
        ext_seen.add(word)
        extra.append((word, syllables))
    ext_filled = assign_freqs(extra, 0, len(extra), 45_000, 30_000)
    extended_rows.extend((w, s, f) for w, s, f in ext_filled)
    return builtin_rows, extended_rows


def write_pack(
    path: Path,
    pack_id: str,
    name: str,
    description: str,
    version: int,
    source: str,
    rows: list[tuple[str, str, int]],
) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    lines = [
        f"# id={pack_id}",
        f"# name={name}",
        f"# description={description}",
        f"# version={version}",
        f"# source={source}",
    ]
    for word, syllables, freq in rows:
        lines.append(f"{word}\t{syllables}\t{freq}")
    with path.open("w", encoding="utf-8", newline="\n") as handle:
        handle.write("\n".join(lines) + "\n")
    print(f"wrote {path.relative_to(ROOT)}: rows={len(rows)} bytes={path.stat().st_size}", flush=True)


def main() -> None:
    valid = load_valid_syllables()
    rime_words, char_pinyin = load_rime()
    resolver = PinyinResolver(rime_words, valid)
    print(f"rime words={len(rime_words)} chars={len(char_pinyin)} valid syllables={len(valid)}", flush=True)

    seed_data: dict[str, tuple[list[tuple[str, str, int]], dict[str, str]]] = {}
    for name in BUILTIN_NAMES:
        seed_data[name] = parse_seed_rows(name, valid)

    used_words: set[str] = set()
    for name in BUILTIN_NAMES:
        used_words.update(word for word, _, _ in seed_data[name][0])

    # ------------------------------------------------------------------
    # Build candidate pools.
    # ------------------------------------------------------------------
    pools: dict[str, list[tuple[str, str, float]]] = {}

    # THUOCL IT -> tech
    tech_curated = collect_curated(resolver, "tech", TECH_STRONG)
    tech_curated_words = {word for word, _ in tech_curated}
    tech_pool: list[tuple[str, str, float]] = []
    for word, df in load_thuocl("IT"):
        if word in tech_curated_words or not word_filter(word, "tech"):
            continue
        syllables = resolver.resolve(word)
        if not syllables:
            continue
        score = math.log10(df + 1) + (1.5 if len(word) <= 4 else 0.0)
        tech_pool.append((word, syllables, score))
    for word, syllables in tech_curated:
        tech_pool.append((word, syllables, 9.0 + math.log10(rime_words.get(word, ("", 100))[1] + 1) * 0.2))
    tech_pool.sort(key=lambda item: (-item[2], item[0]))
    pools["tech"] = tech_pool

    # THUOCL medical -> medical
    medical_pool: list[tuple[str, str, float]] = []
    for word, df in load_thuocl("medical"):
        if not word_filter(word, "medical"):
            continue
        syllables = resolver.resolve(word)
        if not syllables:
            continue
        score = math.log10(df + 1) + (1.2 if len(word) <= 4 else 0.0)
        medical_pool.append((word, syllables, score))
    medical_pool.sort(key=lambda item: (-item[2], item[0]))
    pools["medical"] = medical_pool

    def regulated_pool(
        domain: str,
        thu_name: str,
        strong: list[str],
        medium: list[str],
        exclude_keywords: set[str],
        min_rime_freq: int,
        require_strong_combo: bool,
    ) -> list[tuple[str, str, float]]:
        index = {
            key: weight
            for key, weight in make_keyword_index(strong, medium).items()
            if len(key) >= 2
        }
        rime_index = {key: weight for key, weight in index.items() if key not in exclude_keywords}
        curated = collect_curated(resolver, domain, strong, medium)
        seen = {word for word, _ in curated}
        thu_rows: list[tuple[str, str, float]] = []
        for word, df in load_thuocl(thu_name):
            if word in seen or not word_filter(word, domain):
                continue
            score_b, max_w, boundary_count, _, _ = boundary_stats(word, index)
            if max_w < 10 and not (boundary_count >= 2 and max_w >= 4):
                continue
            syllables = resolver.resolve(word)
            if not syllables:
                continue
            total = math.log10(df + 1) + min(score_b, 20.0) * 0.12 + (0.4 if len(word) <= 4 else 0.0)
            thu_rows.append((word, syllables, total))
            seen.add(word)
        thu_rows.sort(key=lambda item: (-item[2], item[0]))
        rime_rows: list[tuple[str, str, float]] = []
        for word, (syllables, freq) in rime_words.items():
            if word in seen or freq < min_rime_freq:
                continue
            if not word_filter(word, domain, rime=True):
                continue
            score_b, max_w, boundary_count, strong_count, long_strong = boundary_stats(word, rime_index)
            if require_strong_combo:
                if not (long_strong or (boundary_count >= 2 and strong_count >= 1)):
                    continue
            elif max_w < 10 and not (boundary_count >= 2 and max_w >= 4):
                continue
            total = math.log10(freq + 1) + min(score_b, 20.0) * 0.10 + (0.4 if len(word) <= 4 else 0.0)
            rime_rows.append((word, syllables, total))
        rime_rows.sort(key=lambda item: (-item[2], item[0]))
        print(
            f"{domain} pool curated={len(curated)} thuocl={len(thu_rows)} rime={len(rime_rows)}",
            flush=True,
        )
        return [(word, syllables, 99.0) for word, syllables in curated] + thu_rows + rime_rows

    pools["legal"] = regulated_pool(
        "legal",
        "legal",
        LEGAL_STRONG,
        LEGAL_MEDIUM,
        {"法律", "责任", "执行"},
        100,
        True,
    )
    pools["finance"] = regulated_pool(
        "finance",
        "finance",
        FINANCE_STRONG,
        FINANCE_MEDIUM,
        {"压力", "突破", "支撑", "反弹", "回调", "盘整", "通道", "嵌套", "穿透", "流动", "夏普", "主板"},
        300,
        False,
    )

    # Office and hot: curated terms plus boundary-matched RIME vocabulary.
    def rime_ranked_pool(
        domain: str,
        strong: list[str],
        medium: list[str],
        exclude_keywords: set[str],
        allow_single_strong: bool,
        curated_lists: tuple[list[str], ...] | None = None,
    ) -> tuple[list[tuple[str, str, float]], list[tuple[str, str, float]]]:
        index = make_keyword_index(strong, medium)
        rime_index = {key: weight for key, weight in index.items() if key not in exclude_keywords}
        curated = collect_curated(resolver, domain, *(curated_lists or (strong, medium)))
        curated_words = {word for word, _ in curated}
        good: list[tuple[str, str, float]] = []
        weak: list[tuple[str, str, float]] = []
        for word, (syllables, freq) in rime_words.items():
            if word in curated_words or not word_filter(word, domain, rime=True):
                continue
            score, max_w, boundary_count, strong_count, long_strong = boundary_stats(word, rime_index)
            if score <= 0:
                continue
            rank = math.log10(freq + 1) + min(score, 18.0) * 0.12 - 0.12 * max(0, len(word) - 4)
            if (boundary_count >= 2 and strong_count >= 1) or long_strong:
                good.append((word, syllables, rank))
            elif allow_single_strong and max_w >= 10 and freq >= 10000:
                weak.append((word, syllables, rank))
            elif domain == "hot" and max_w >= 4 and freq >= 500:
                weak.append((word, syllables, rank))
        good.sort(key=lambda item: (-item[2], item[0]))
        weak.sort(key=lambda item: (-item[2], item[0]))
        print(
            f"{domain} pool curated={len(curated)} good={len(good)} weak={len(weak)}",
            flush=True,
        )
        curated_rows = [(word, syllables, 99.0) for word, syllables in curated]
        return curated_rows + good, weak

    office_good, office_weak = rime_ranked_pool(
        "office",
        OFFICE_STRONG,
        OFFICE_MEDIUM,
        {"事故"},
        True,
    )
    hot_good, hot_weak = rime_ranked_pool(
        "hot",
        HOT_DISCOVERY_STRONG,
        HOT_DISCOVERY_MEDIUM,
        set(),
        False,
        curated_lists=(HOT_CORE_STRONG, HOT_MEDIUM),
    )
    pools["office"] = office_good + office_weak
    pools["hot"] = hot_good + hot_weak

    builtin_targets = {
        "hot": 900,
        "names": 1500,
        "office": 1200,
        "tech": 1800,
        "medical": 1800,
        "legal": 1050,
        "finance": 1050,
    }
    extended_targets = {
        "hot": 1800,
        "names": 5000,
        "office": 2200,
        "tech": 5000,
        "medical": 5000,
        "legal": 5000,
        "finance": 3500,
    }

    output_rows: dict[str, tuple[list[tuple[str, str, int]], list[tuple[str, str, int]]]] = {}
    for name in ("hot", "names", "office", "tech", "medical", "legal", "finance"):
        seeds, headers = seed_data[name]
        if name == "names":
            b, e = build_names(valid, resolver, char_pinyin, seeds, builtin_targets[name], extended_targets[name], used_words)
        else:
            b, e = build_from_pool(
                name,
                seeds,
                headers,
                pools[name],
                builtin_targets[name],
                extended_targets[name],
                used_words,
                (90_000, 50_000),
                (50_000, 30_000),
            )
        output_rows[name] = (b, e)

    # Write built-in assets and official extended packs.
    for name, (builtin_rows, extended_rows) in output_rows.items():
        if name != "hot":
            # Built-in hot.tsv is replaced by the online auto-updating sub_hot_live pack.
            bid, bname, bdesc = BUILTIN_NAMES[name]
            heads = seed_data[name][1]
            write_pack(
                ASSET_PACKS / f"{name}.tsv",
                bid,
                heads.get("name", bname),
                bdesc,
                2,
                "内置离线词包（人工整理 + 雾凇拼音/THUOCL 扩展）",
                builtin_rows,
            )
        eid, ename, edesc = EXTENDED_NAMES[name]
        write_pack(
            EXTENDED_PACKS / f"{name}.tsv",
            eid,
            ename,
            edesc,
            1,
            "官方扩展离线词包（雾凇拼音/THUOCL 等开放词表整理）",
            extended_rows,
        )
        print(f"pack {name}: builtin={len(builtin_rows)} extended={len(extended_rows)}", flush=True)


if __name__ == "__main__":
    main()
