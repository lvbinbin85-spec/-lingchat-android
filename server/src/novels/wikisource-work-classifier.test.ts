import { test } from "node:test";
import assert from "node:assert/strict";
import { isRecognizedClassicalNovelTitle } from "./wikisource-work-classifier.js";

test("recognizes known Chinese classical fiction titles", () => {
  for (const title of [
    "三國演義",
    "初刻拍案驚奇",
    "金瓶梅 (崇禎本)",
    "楊家將演義",
    "紅樓夢",
    "水滸傳",
    "官場現形記",
    "二十年目睹之怪現狀",
    "老殘遊記",
    "孽海花",
    "海上花列傳"
  ]) {
    assert.equal(isRecognizedClassicalNovelTitle(title), true, title);
  }
});

test("does not classify historical records, essays, or military manuals as novels", () => {
  for (const title of [
    "元史 (維基文庫點校本)",
    "日知錄 (維基文庫點校本)",
    "紀效新書",
    "本草綱目",
    "了凡四訓"
  ]) {
    assert.equal(isRecognizedClassicalNovelTitle(title), false, title);
  }
});
