/**
 * Research-backed source register for the unified 夏小集 novel catalog.
 *
 * This is an integration backlog, not a claim that any listed commercial
 * provider is connected. Commercial source content, metadata and cover art
 * require the relevant provider/rights-holder permission. Open catalog feeds
 * still require per-title and per-territory rights checks before import.
 */
export type NovelMarketSourceKind =
  | "COMMERCIAL_READING_PLATFORM"
  | "OPEN_TEXT_COLLECTION"
  | "METADATA_DISCOVERY";

export type NovelMarketIntegrationMode =
  | "LICENSED_PARTNER_FEED_REQUIRED"
  | "OPEN_FEED_WITH_PER_TITLE_RIGHTS_REVIEW"
  | "METADATA_ONLY_NO_GENERAL_FULL_TEXT";

export interface NovelMarketSource {
  id: string;
  name: string;
  aliases: readonly string[];
  region: "CN" | "GLOBAL";
  kind: NovelMarketSourceKind;
  integrationMode: NovelMarketIntegrationMode;
  officialUrl: string;
  cooperationUrl?: string;
  notes: string;
}

export const NOVEL_MARKET_SOURCES: readonly NovelMarketSource[] = [
  {
    id: "yuewen",
    name: "阅文集团",
    aliases: ["起点中文网", "QQ阅读", "创世中文网", "云起书院", "Webnovel"],
    region: "GLOBAL",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.yuewen.com/",
    cooperationUrl: "https://www.yuewen.com/contact",
    notes: "出版电子书、数字内容及海外业务按具体授权范围洽谈；平台会员权益不自动转授给夏小集。"
  },
  {
    id: "qimao-zongheng",
    name: "七猫／纵横文学",
    aliases: ["七猫免费小说", "七猫中文网", "纵横中文网", "熊猫看书", "梧桐中文网"],
    region: "CN",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.qimao.com/",
    cooperationUrl: "https://m.qm989.com/contact.html",
    notes: "官方公开版权输出、版权引入和内容分销合作渠道；书目、正文与封面均需核实授权范围。"
  },
  {
    id: "fanqie",
    name: "番茄小说",
    aliases: ["番茄小说网", "番茄免费小说"],
    region: "CN",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://fanqienovel.com/",
    cooperationUrl: "https://fanqienovel.com/welfare/",
    notes: "公开页面可查作者版权收益模式；尚未核实到可供第三方批量导入全文的开放接口。"
  },
  {
    id: "jinjiang",
    name: "晋江文学城",
    aliases: ["晋江小说阅读"],
    region: "CN",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.jjwxc.net/",
    cooperationUrl: "https://m.jjwxc.net/help/contact",
    notes: "官方列有手机阅读授权合作渠道；公开联系说明称暂不接受个人合作，需公司主体洽谈。"
  },
  {
    id: "ireader",
    name: "掌阅",
    aliases: ["掌阅小说", "掌阅书城", "得间免费小说", "红薯中文", "iReader"],
    region: "GLOBAL",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://ireader.com.cn/",
    cooperationUrl: "https://ireader.com.cn/index.php?ca=about.Us&pca=channel.index",
    notes: "官方介绍已与大量版权方合作；需单独确认第三方书目、封面及站内全文授权的接入条件。"
  },
  {
    id: "migu",
    name: "咪咕数媒",
    aliases: ["咪咕阅读", "咪咕文学", "咪咕悦看", "咪咕云书店"],
    region: "CN",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.cmread.com/",
    cooperationUrl: "https://www.cmread.com/wenxuenew/content_join",
    notes: "官方内容合作流程要求机构资质、书单、授权文件和内容样本，评审通过后签约并开通管理平台。"
  },
  {
    id: "chinese-online",
    name: "中文在线",
    aliases: ["17K小说", "四月天小说", "汤圆创作", "万丈书城", "奇想宇宙"],
    region: "CN",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.col.com/",
    cooperationUrl: "https://www.col.com/list-n14q5tyc/lianxixinxi/1/10",
    notes: "官方列有17K、出版机构版权、移动阅读及版权分销合作入口。"
  },
  {
    id: "tadu",
    name: "塔读文学",
    aliases: ["塔读小说"],
    region: "CN",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.tadu.com/",
    cooperationUrl: "https://www.tadu.com/help/cooperate",
    notes: "官方商务页单列版权分销合作，并提供合作流程及协议/接口文档入口。"
  },
  {
    id: "weread",
    name: "微信读书",
    aliases: ["微信读书电子书", "微信读书有声书"],
    region: "CN",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://weread.qq.com/",
    cooperationUrl: "https://cdn.weread.qq.com/app/weread_setting_connect_us.html",
    notes: "公开版权合作流程包括授权沟通、合同签署、书籍/有声源文件提供、上架运营和结算。"
  },
  {
    id: "douban-read",
    name: "豆瓣阅读",
    aliases: ["豆瓣阅读原创作品"],
    region: "CN",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://read.douban.com/",
    cooperationUrl: "https://read.douban.com/contact",
    notes: "官方列出机构方内容入驻、图书出版及影视版权联系渠道；具体电子阅读授权需另行确认。"
  },
  {
    id: "ciweimao",
    name: "刺猬猫阅读",
    aliases: ["刺猬猫"],
    region: "CN",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.ciweimao.com/",
    cooperationUrl: "https://author.ciweimao.com/inset_view/signup_protocol",
    notes: "作者协议对合作伙伴使用作品的权利范围作有限描述；不能据此推定第三方可获取完整付费章节。"
  },
  {
    id: "changpei",
    name: "长佩文学",
    aliases: ["长佩文学城"],
    region: "CN",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://changpeiwenxue.com.cn/",
    cooperationUrl: "https://changpeiwenxue.com.cn/",
    notes: "公开页面提及版权合作通道；站内全文、封面和元数据的跨平台授权范围仍待商务确认。"
  },
  {
    id: "shuqi",
    name: "书旗小说",
    aliases: ["阿里文学", "书旗原创"],
    region: "CN",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.shuqi.com/",
    cooperationUrl: "https://beta-write.shuqi.com/",
    notes: "公开用户协议确认书旗提供在线阅读服务；尚未核实到第三方批量全文开放接口。"
  },
  {
    id: "iqiyi-novel",
    name: "爱奇艺小说",
    aliases: ["爱奇艺文学"],
    region: "CN",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.iqiyi.com/",
    cooperationUrl: "https://www.iqiyi.com/common/novel.html",
    notes: "官方公布文学作品合作和版权采购模式，具体作品权利需逐项签约。"
  },
  {
    id: "dianzhong",
    name: "点众阅读",
    aliases: ["点众免费小说", "点众文学"],
    region: "CN",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.ishugui.com/",
    cooperationUrl: "https://www.ishugui.com/contact",
    notes: "官方合作页接受拥有小说版权并希望在平台发行的合作方；跨平台阅读授权需另行确认。"
  },
  {
    id: "huawei-reading",
    name: "华为阅读",
    aliases: ["华为阅读精品书"],
    region: "CN",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://consumer.huawei.com/cn/mobileservices/books/",
    cooperationUrl: "https://consumer.huawei.com/cn/mobileservices/books/",
    notes: "官方介绍其内容来自大量合作伙伴；没有据此推定开放API，需商务确认。"
  },
  {
    id: "tianyi-reading",
    name: "天翼阅读",
    aliases: ["天翼阅读平台"],
    region: "CN",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.189.cn/",
    cooperationUrl: "https://www.189.cn/",
    notes: "按内容合作伙伴签约、授权和分销方式接入；当前尚未确认官方公开自助导入接口。"
  },
  {
    id: "webnovel",
    name: "Webnovel",
    aliases: ["起点国际", "海外网文"],
    region: "GLOBAL",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.webnovel.com/",
    cooperationUrl: "https://www.yuewen.com/contact",
    notes: "阅文海外业务联系入口；英文/翻译作品及封面权利需按地区和作品单独核对。"
  },
  {
    id: "tapas-entertainment",
    name: "Tapas Entertainment",
    aliases: ["Tapas", "Radish Fiction", "Wuxiaworld"],
    region: "GLOBAL",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.tapasentertainment.com/",
    cooperationUrl: "https://www.tapasentertainment.com/",
    notes: "官方介绍其品牌组合含Tapas、Radish和Wuxiaworld；媒体/内容授权须通过正式合作流程。"
  },
  {
    id: "wattpad",
    name: "Wattpad",
    aliases: ["Wattpad Stories"],
    region: "GLOBAL",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.wattpad.com/",
    notes: "本轮未核实到面向第三方阅读器的公开批量全文接口；需官方授权和作者/权利人权利链核验。"
  },
  {
    id: "zhihu-salt",
    name: "盐言故事",
    aliases: ["知乎盐言", "知乎盐言故事"],
    region: "CN",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.zhihu.com/",
    cooperationUrl: "https://cp.zhihu.com/",
    notes: "知乎官方内容合作平台；需由平台确认可供第三方站内阅读的作品范围、书目接口和权利文件。"
  },
  {
    id: "zhulang",
    name: "逐浪小说",
    aliases: ["新小说吧", "逐浪小说APP"],
    region: "CN",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.zhulang.com/",
    cooperationUrl: "https://www.zhulang.com/help/contact.html",
    notes: "官方公开版权合作和内容合作联系渠道；需确认具体作品在夏小集内展示与全文阅读的授权。"
  },
  {
    id: "goodnovel",
    name: "GoodNovel",
    aliases: ["New Reading", "BueNovela"],
    region: "GLOBAL",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.goodnovel.com/",
    cooperationUrl: "https://www.goodnovel.com/contact",
    notes: "运营主体为新加坡 New Reading Technology PTE. LTD.；平台用户许可仅限按平台功能访问和使用，不构成向夏小集再授权。"
  },
  {
    id: "dreame",
    name: "Dreame",
    aliases: ["Dreame Fiction", "STARY"],
    region: "GLOBAL",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.ringdomstory.com/",
    cooperationUrl: "https://www.ringdomstory.com/contact.html",
    notes: "官方条款列明运营主体为新加坡 STARY PTE. LTD.；需取得单独的第三方站内阅读授权。"
  },
  {
    id: "inkitt",
    name: "Inkitt",
    aliases: ["Inkitt Stories"],
    region: "GLOBAL",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.inkitt.com/",
    cooperationUrl: "https://www.inkitt.com/imprint",
    notes: "作者自助发布平台；其版权说明要求未经权利人同意不得复制/处理受保护内容，未核实到第三方批量全文feed。"
  },
  {
    id: "faloo",
    name: "飞卢小说",
    aliases: ["飞卢中文网", "飞卢小说APP"],
    region: "CN",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.faloo.com/",
    cooperationUrl: "https://www.faloo.com/",
    notes: "官方区分市场/渠道合作与版权内容合作；须取得对应作品的夏小集站内阅读及封面/简介展示授权。"
  },
  {
    id: "shudan",
    name: "书耽",
    aliases: ["书耽小说", "书耽文学"],
    region: "CN",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.shubl.com/",
    cooperationUrl: "https://author.shubl.com/inset_view/signup_protocol",
    notes: "作者协议仅在平台所获授权范围内允许合作伙伴使用公众阅读章节；不能据此推定全本或付费章节可被第三方导入。"
  },
  {
    id: "amazon-kindle",
    name: "Amazon Kindle",
    aliases: ["Kindle Store", "KDP"],
    region: "GLOBAL",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.amazon.com/kindle-dbs/storefront",
    cooperationUrl: "https://kdp.amazon.com/",
    notes: "KDP面向作者/权利人自出版并在Kindle分发，不是向第三方阅读器开放全店目录的接口；仅可导入拥有站外分发权的作品。"
  },
  {
    id: "apple-books",
    name: "Apple Books",
    aliases: ["Apple 图书"],
    region: "GLOBAL",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://books.apple.com/",
    cooperationUrl: "https://itunespartner.apple.com/books/",
    notes: "官方通过iTunes Connect和出版社/聚合商交付EPUB、元数据与封面；上架Apple Books不等于授予夏小集再次分发权。"
  },
  {
    id: "everand",
    name: "Everand",
    aliases: ["Scribd", "Scribd Premium"],
    region: "GLOBAL",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.everand.com/",
    cooperationUrl: "https://www.scribdinc.com/commitments",
    notes: "官方说明Everand内容通过与出版社及权利人的直接许可和分销协议提供；第三方集成需单独签约。"
  },
  {
    id: "novelcat",
    name: "NovelCat",
    aliases: ["Novel Cat"],
    region: "GLOBAL",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.novel-cat.com/",
    cooperationUrl: "https://www.novel-cat.com/contactUs",
    notes: "官方联系方式单列版权与商务合作邮箱；作者投稿许可并不自动授予第三方阅读器全文权利。"
  },
  {
    id: "readict",
    name: "Readict",
    aliases: ["Readict Novel"],
    region: "GLOBAL",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.readictnovel.com/",
    cooperationUrl: "https://www.readictnovel.com/about",
    notes: "官方提供作者发布及合作联系渠道；需与平台/作者核验作品、封面和应用内阅读授权。"
  },
  {
    id: "webfic",
    name: "Webfic",
    aliases: ["点众海外阅读"],
    region: "GLOBAL",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.webfic.com/",
    cooperationUrl: "https://www.webfic.com/business",
    notes: "官方商务页面区分小说发行、脚本及英文作品合作；需对夏小集获得的权利范围另行确认。"
  },
  {
    id: "noveltoon",
    name: "NovelToon",
    aliases: ["MangaToon小说"],
    region: "GLOBAL",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://noveltoon.mangatoon.mobi/",
    cooperationUrl: "https://mangatoon.mobi/privacy/en?_app_id=2",
    notes: "官方条款要求复制/汇编或其他使用服务内容须事先取得书面同意；平台上作者投稿权利不可自动转授。"
  },
  {
    id: "royal-road",
    name: "Royal Road",
    aliases: ["RoyalRoad Fiction"],
    region: "GLOBAL",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.royalroad.com/",
    cooperationUrl: "https://www.royalroad.com/support/knowledgebase/114",
    notes: "以作者上传原创作品为主；官方指南要求上传者拥有必要权利。站内可读不意味着平台或夏小集拥有第三方全文分发权。"
  },
  {
    id: "google-play-books",
    name: "Google Play Books",
    aliases: ["Google Play 图书"],
    region: "GLOBAL",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://play.google.com/store/books",
    cooperationUrl: "https://support.google.com/books/partner/",
    notes: "出版社/作者通过Partner Center上传EPUB/PDF并设定销售地区；这不是第三方阅读器可读取的通用全文接口。"
  },
  {
    id: "kobo",
    name: "Rakuten Kobo",
    aliases: ["Kobo Writing Life", "Kobo Plus"],
    region: "GLOBAL",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.kobo.com/",
    cooperationUrl: "https://www.kobo.com/sg/en/p/writinglife",
    notes: "作者/出版社通过Kobo Writing Life分发自己拥有数字权利的作品；其零售/合作渠道不自动向夏小集授权。"
  },
  {
    id: "bookwalker",
    name: "BOOK☆WALKER",
    aliases: ["BookWalker Global", "BOOK WALKER"],
    region: "GLOBAL",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://bookwalker.com/",
    cooperationUrl: "https://bookwalker.com/publishers",
    notes: "官方说明直接与出版社合作提供正版授权漫画、轻小说和有声书；第三方App须另外取得权利许可。"
  },
  {
    id: "barnes-noble-nook",
    name: "Barnes & Noble NOOK",
    aliases: ["NOOK Books", "B&N Press"],
    region: "GLOBAL",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.nook.com/",
    cooperationUrl: "https://www.barnesandnobleinc.com/publishers-authors/barnes-and-noble-press/",
    notes: "B&N Press是作者/出版社自出版渠道；出版/零售上架并不授予夏小集复制和分发权。"
  },
  {
    id: "novelplus",
    name: "NovelPlus",
    aliases: ["NovelPlus Malaysia"],
    region: "GLOBAL",
    kind: "COMMERCIAL_READING_PLATFORM",
    integrationMode: "LICENSED_PARTNER_FEED_REQUIRED",
    officialUrl: "https://www.novelplus.co/",
    cooperationUrl: "https://www.novelplus.co/",
    notes: "马来西亚马来语小说平台；官网列有公司商务联系邮箱，需按版权方/平台范围洽谈站内阅读权。"
  },
  {
    id: "wikisource-zh",
    name: "维基文库中文",
    aliases: ["Wikisource"],
    region: "GLOBAL",
    kind: "OPEN_TEXT_COLLECTION",
    integrationMode: "OPEN_FEED_WITH_PER_TITLE_RIGHTS_REVIEW",
    officialUrl: "https://zh.wikisource.org/",
    cooperationUrl: "https://en.wikisource.org/wiki/Wikisource:REUSE",
    notes: "可用开放API取数；必须核验每部作品在目标地区的公有领域/许可、署名和相同方式共享要求。"
  },
  {
    id: "project-gutenberg",
    name: "Project Gutenberg",
    aliases: ["古腾堡计划"],
    region: "GLOBAL",
    kind: "OPEN_TEXT_COLLECTION",
    integrationMode: "OPEN_FEED_WITH_PER_TITLE_RIGHTS_REVIEW",
    officialUrl: "https://www.gutenberg.org/",
    cooperationUrl: "https://www.gutenberg.org/ebooks/offline_catalogs.html",
    notes: "提供OPDS和机器可读目录；美国公有领域状态不自动等于中国或其他地区公有领域。"
  },
  {
    id: "standard-ebooks",
    name: "Standard Ebooks",
    aliases: ["StandardEbooks"],
    region: "GLOBAL",
    kind: "OPEN_TEXT_COLLECTION",
    integrationMode: "OPEN_FEED_WITH_PER_TITLE_RIGHTS_REVIEW",
    officialUrl: "https://standardebooks.org/",
    cooperationUrl: "https://standardebooks.org/about/standard-ebooks-and-the-public-domain",
    notes: "电子书与封面采用美国公有领域范围；仍需逐本判断夏小集目标发行地区的权利状态。"
  },
  {
    id: "open-library",
    name: "Open Library",
    aliases: ["Internet Archive Open Library"],
    region: "GLOBAL",
    kind: "METADATA_DISCOVERY",
    integrationMode: "METADATA_ONLY_NO_GENERAL_FULL_TEXT",
    officialUrl: "https://openlibrary.org/",
    cooperationUrl: "https://openlibrary.org/developers/api",
    notes: "API和数据转储可提供书目/封面元数据；官方明确不建议作为第三方高流量或批量商业数据后端，电子书访问受借阅/许可约束。"
  },
  {
    id: "google-books",
    name: "Google Books",
    aliases: ["Google 图书"],
    region: "GLOBAL",
    kind: "METADATA_DISCOVERY",
    integrationMode: "METADATA_ONLY_NO_GENERAL_FULL_TEXT",
    officialUrl: "https://books.google.com/",
    cooperationUrl: "https://developers.google.com/books/docs/v1/using",
    notes: "API提供公开书目及按地区限制的viewability/preview信息；不能把普通预览当作可导入的完整正文。"
  }
] as const satisfies readonly NovelMarketSource[];

export function validateNovelMarketSources(): void {
  const seen = new Set<string>();
  for (const source of NOVEL_MARKET_SOURCES) {
    if (seen.has(source.id)) throw new Error(`Duplicate novel source id: ${source.id}`);
    seen.add(source.id);
    if (!source.name.trim() || !source.officialUrl.startsWith("https://")) {
      throw new Error(`Invalid novel source record: ${source.id}`);
    }
    if (
      source.kind === "METADATA_DISCOVERY" &&
      source.integrationMode !== "METADATA_ONLY_NO_GENERAL_FULL_TEXT"
    ) {
      throw new Error(`Metadata-only source cannot claim full-text ingestion: ${source.id}`);
    }
  }
}
