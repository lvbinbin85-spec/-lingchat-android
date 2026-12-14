# 夏小集授权小说批量导入格式（JSONL）

**版本：2026-12-14。** 本规范供已取得明确站内阅读授权的内容合作方使用。没有签署授权或开放许可的商业平台不得用抓取内容填充此文件。

## 导入前必须确认

每本作品必须同时具备：
- 夏小集可在应用内提供正文阅读的权利（仅允许在原平台阅读不够）。
- 可在夏小集展示书名、作者、简介等书目元数据的权利。
- 若提供封面，必须另有封面展示权利；没有封面授权就把 coverUrl 设为 null。
- 覆盖目标地区的有效权利起止时间、授权合同/授权单编号或逐本开放许可证明。
- 正文的来源和署名/许可信息；章节必须从第1章连续编号。
- rightsTerritory 使用 WORLD 或 ISO 3166-1 alpha-2 国家/地区代码，如 CN、SG。应用根据账号资料地区限制可见作品；未填写或无法识别地区的账号只看到 WORLD 作品。

严禁在文件里放平台密码、用户 Cookie、会员令牌、DRM 密钥或任何可绕过平台访问控制的资料。

## 一行一本作品

文件编码 UTF-8，格式 JSON Lines。每一行是一个完整作品对象，包含其完整章节。建议由合作方按授权范围生成，不要把不完整的连载章节集作为“全本”发布。最多 10,000 章/本、正文总量最多 2,500 万字符/本；书单按行流式读取，不会把 1 万本的全部正文同时加载进内存。

示例（虚构数据，仅用于说明字段，不是可导入的真实版权内容）：

~~~json
{
  "provider": "partner-demo",
  "providerBookId": "demo-book-001",
  "title": "授权示例作品",
  "author": "示例作者",
  "description": "由合作方授权用于夏小集内展示的简介。",
  "coverUrl": "https://cdn.partner.example/covers/demo-book-001.jpg",
  "coverDisplayAllowed": true,
  "coverLicenseReference": "DEMO-CONTRACT-001#cover",
  "metadataDisplayAllowed": true,
  "readerAccess": "IN_APP_GRANTED",
  "category": "都市",
  "tags": ["都市", "成长"],
  "rightsBasis": "PARTNER_LICENSE",
  "rightsEvidenceReference": "contracts/DEMO-CONTRACT-001",
  "authorizationReference": "DEMO-CONTRACT-001",
  "rightsTerritory": "SG",
  "rightsStartAt": "2026-01-01T00:00:00.000Z",
  "rightsEndAt": "2027-01-01T00:00:00.000Z",
  "licenseReference": "DEMO-CONTRACT-001",
  "attributionText": "由示例权利人授权，按合同保留署名。",
  "sourceUrl": "https://partner.example/books/demo-book-001",
  "isCompleted": true,
  "sortWeight": 0,
  "chapters": [
    {
      "chapterNumber": 1,
      "title": "第一章",
      "content": "此处为合作方授权交付的章节正文。",
      "sourceUrl": "https://partner.example/books/demo-book-001/chapters/1",
      "licenseReference": "DEMO-CONTRACT-001",
      "attributionText": "示例权利人授权的数字文本。"
    }
  ]
}
~~~

## 字段说明

| 字段 | 要求 | 说明 |
|---|---|---|
| provider / providerBookId | 必填 | 来源代号、该来源内的唯一作品 ID |
| title / author / description | 必填 | 书名、作者、简介 |
| coverUrl | 可空 | 必须使用 HTTPS；非空时 coverDisplayAllowed:true 与 coverLicenseReference 必填 |
| metadataDisplayAllowed | 必须为 true | 书名、作者、简介等元数据允许在夏小集展示 |
| readerAccess | 必须为 IN_APP_GRANTED | 权利人明确授予夏小集应用内阅读权 |
| rightsBasis | 必填 | PARTNER_LICENSE、PUBLIC_DOMAIN 或 OPEN_LICENSE |
| rightsEvidenceReference | 必填 | 授权合同/开放许可/公有领域核验的可追溯证据编号或 URL |
| authorizationReference | 商业授权必填 | 合同编号/授权单编号 |
| rightsTerritory | 必填 | WORLD 或 ISO alpha-2 国家/地区代码 |
| rightsStartAt / rightsEndAt | 必填/可空 | ISO 8601 时间；只有正在生效的授权才允许导入 |
| licenseReference / attributionText | 必填 | 许可链接和阅读器中展示的署名/许可说明 |
| sourceUrl | 必填 | 作品来源页面，必须 HTTPS |
| chapters | 至少1章 | 完整章节列表，章号从1开始且连续；章节可单独提供来源和许可覆盖值 |

## 安全导入命令

只有在人工核对合同、地区、元数据、封面和正文授权后，才能在受控服务器环境执行：

~~~bash
NOVEL_FEED_APPROVED=true npm run catalog:import-licensed-feed -- ./approved-feed.jsonl
~~~

NOVEL_FEED_APPROVED=true 是人工审查闸门，不是自动授权机制。导入程序还会校验章节连续性、重复作品 ID、封面独立许可、HTTPS 地址、许可期限和权利字段。作品和章节先保持隐藏；所有章节保存成功并核验完整后才一起发布。已发布作品若与新 feed 不完全一致，会拒绝原地覆盖，必须走单独审核过的版本迁移。

## 当前状态

本格式是批量接入能力，不意味着已有平台授权或已导入 1 万本。商业来源仍需先签约并由平台提供正式 feed/API/文件。开放来源仍需按作品和目标地区逐本核实权利。当前生产书库仍只有已核验的《三国演义》120章；其封面 URL 为空。
