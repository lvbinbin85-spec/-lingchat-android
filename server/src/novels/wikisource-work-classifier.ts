/** Conservative classification for Chinese Wikisource full-text candidates.
 * Unknown titles are not imported into the novel list by guesswork. Extend this
 * list only after confirming that the work is actually narrative fiction.
 */
const NOVEL_TITLE_PATTERNS: readonly RegExp[] = [
  /演義|演义/,
  /拍案驚奇|拍案惊奇/,
  /金瓶梅/,
  /三國演義|三国演义/,
  /水滸|水浒/,
  /西遊|西游/,
  /紅樓夢|红楼梦/,
  /儒林外史/,
  /鏡花緣|镜花缘/,
  /封神演義|封神演义/,
  /隋唐演義|隋唐演义/,
  /說岳全傳|说岳全传/,
  /說唐全傳|说唐全传/,
  /三俠五義|三侠五义/,
  /七俠五義|七侠五义/,
  /聊齋志異|聊斋志异/,
  /東周列國志|东周列国志/,
  /兒女英雄傳|儿女英雄传/,
  /綠野仙蹤|绿野仙踪/,
  /醒世姻緣傳|醒世姻缘传/,
  /好逑傳|好逑传/,
  /玉嬌梨|玉娇梨/,
  /平山冷燕/,
  /續金瓶梅|续金瓶梅/,
  /英烈傳|英烈传/,
  /飛龍全傳|飞龙全传/,
  /三寶太監西洋記|三宝太监西洋记/,
  /官場現形記|官场现形记/,
  /二十年目睹之怪現狀|二十年目睹之怪现状/,
  /老殘遊記|老残游记/,
  /孽海花/,
  /海上花列傳|海上花列传/,
  /九尾龜|九尾龟/
];

export function isRecognizedClassicalNovelTitle(title: string): boolean {
  const normalized = title.replace(/_/g, " ").trim();
  return NOVEL_TITLE_PATTERNS.some((pattern) => pattern.test(normalized));
}
