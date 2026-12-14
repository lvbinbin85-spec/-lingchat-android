/**
 * Resolve a user's profile region to a two-letter territory code for content
 * licensing. Unknown/blank regions intentionally return null; the catalog then
 * only exposes works whose permission is WORLD-wide.
 */
const territoryAliases: ReadonlyArray<readonly [string, string]> = [
  ["中国", "CN"], ["中国大陆", "CN"], ["大陆", "CN"], ["新加坡", "SG"], ["singapore", "SG"],
  ["香港", "HK"], ["hong kong", "HK"], ["澳门", "MO"], ["macau", "MO"], ["macao", "MO"],
  ["台湾", "TW"], ["taiwan", "TW"], ["美国", "US"], ["united states", "US"], ["usa", "US"],
  ["英国", "GB"], ["united kingdom", "GB"], ["uk", "GB"], ["加拿大", "CA"], ["canada", "CA"],
  ["澳大利亚", "AU"], ["australia", "AU"], ["新西兰", "NZ"], ["new zealand", "NZ"],
  ["日本", "JP"], ["japan", "JP"], ["韩国", "KR"], ["south korea", "KR"],
  ["马来西亚", "MY"], ["malaysia", "MY"], ["泰国", "TH"], ["thailand", "TH"],
  ["印度", "IN"], ["india", "IN"], ["菲律宾", "PH"], ["philippines", "PH"],
  ["印度尼西亚", "ID"], ["indonesia", "ID"], ["越南", "VN"], ["vietnam", "VN"],
  ["法国", "FR"], ["france", "FR"], ["德国", "DE"], ["germany", "DE"],
  ["意大利", "IT"], ["italy", "IT"], ["西班牙", "ES"], ["spain", "ES"],
  ["巴西", "BR"], ["brazil", "BR"]
];

export function resolveNovelTerritory(profileRegion: string | null | undefined): string | null {
  const value = profileRegion?.trim();
  if (!value) return null;
  const upper = value.toUpperCase();
  if (/^[A-Z]{2}$/.test(upper)) return upper;
  const leadingIso = upper.match(/^([A-Z]{2})(?:\b|[,/ -])/);
  if (leadingIso) return leadingIso[1] ?? null;
  const lower = value.toLowerCase();

  // Prefer specific special administrative regions before the broader China
  // alias when a profile string contains both ("香港, 中国").
  if (lower.includes("香港") || lower.includes("hong kong")) return "HK";
  if (lower.includes("澳门") || lower.includes("macau") || lower.includes("macao")) return "MO";
  if (lower.includes("台湾") || lower.includes("taiwan")) return "TW";

  const aliases = [...territoryAliases].sort((a, b) => b[0].length - a[0].length);
  for (const [alias, code] of aliases) {
    if (lower === alias.toLowerCase() || lower.startsWith(alias.toLowerCase() + ",") ||
        lower.startsWith(alias.toLowerCase() + " ") || lower.includes(alias.toLowerCase())) {
      return code;
    }
  }
  return null;
}
