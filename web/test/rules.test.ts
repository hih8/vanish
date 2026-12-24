import assert from "node:assert/strict";
import { test } from "node:test";
import { countWords, SessionEngine } from "../src/engine.ts";
import type { Goal } from "../src/engine.ts";
import { draftTitle, safeFileName, UniqueNames } from "../src/names.ts";

const engine = (goal: Goal = { type: "time", minutes: 1 }, hardcore = false) => new SessionEngine({ goal, hardcore });

test("the clock starts with the first keystroke", () => {
  const e = engine();
  e.tick(1_000_000);
  assert.equal(e.status, "waiting");
});

test("idling erases everything", () => {
  const e = engine();
  e.onTextChanged("hello", 0);
  e.tick(4_999);
  assert.equal(e.text, "hello");
  e.tick(5_000);
  assert.equal(e.status, "erased");
  assert.equal(e.text, "");
  assert.equal(e.onTextChanged("hello again", 5_001), false);
});

test("deleting does not reset the idle clock", () => {
  const e = engine();
  e.onTextChanged("hello", 0);
  e.onTextChanged("hell", 4_000);
  e.tick(5_000);
  assert.equal(e.status, "erased");
});

test("a time goal completes, but not after a long gap", () => {
  const e = engine();
  for (let second = 0; second < 59; second++) {
    e.onTextChanged("a".repeat(second + 1), second * 1_000);
  }
  e.tick(60_000);
  assert.equal(e.status, "completed");
  const gap = engine();
  gap.onTextChanged("a", 0);
  gap.tick(120_000);
  assert.equal(gap.status, "erased");
});

test("a word goal completes and the text is safe afterwards", () => {
  const e = engine({ type: "words", count: 3 });
  e.onTextChanged("one two", 0);
  assert.equal(e.status, "writing");
  e.onTextChanged("one two t", 100);
  assert.equal(e.status, "completed");
  e.tick(1_000_000);
  assert.equal(e.text, "one two t");
});

test("hardcore mode locks finished words but allows autocorrect", () => {
  const e = engine(undefined, true);
  assert.ok(e.onTextChanged("teh", 0));
  assert.ok(e.onTextChanged("the ", 100));
  assert.ok(!e.onTextChanged("th", 200));
  assert.ok(e.onTextChanged("the cat", 300));
  const back = engine(undefined, true);
  assert.ok(back.onTextChanged("one two th", 0));
  assert.ok(back.onTextChanged("one two", 100));
  assert.ok(!back.onTextChanged("one tw", 200));
  const long = engine(undefined, true);
  const text = "写".repeat(100);
  assert.ok(long.onTextChanged(text, 0));
  assert.ok(!long.onTextChanged(text.slice(0, 60), 100));
  assert.ok(long.onTextChanged(text.slice(0, 80), 200));
});

test("danger rises after the warning delay", () => {
  const e = engine();
  e.onTextChanged("a", 0);
  assert.equal(e.danger(1_500), 0);
  assert.equal(e.danger(5_000), 1);
});

test("composing letters resets the idle clock", () => {
  const e = engine();
  e.onTextChanged("ㅎ", 0);
  e.onTextChanged("하", 3_000);
  e.onTextChanged("한", 6_000);
  e.tick(10_000);
  assert.equal(e.text, "한");
});

test("words are counted in scripts without spaces", () => {
  assert.equal(countWords(" one  two\nthree "), 3);
  assert.equal(countWords("今天很好。"), 4);
  assert.equal(countWords("私は猫です。"), 5);
  assert.equal(countWords("안녕하세요 세계"), 2);
  assert.equal(countWords("用 Android 写"), 3);
  assert.ok(countWords("ฉันรักภาษาไทย") >= 1);
  assert.equal(countWords(""), 0);
});

test("titles use the first words, as in the app", () => {
  assert.equal(draftTitle("\n  Heute war ich mit Leo unterwegs"), "Heute war ich mit");
  assert.equal(draftTitle("Hallo. Mein Name ist"), "Hallo");
  assert.equal(draftTitle("„Hallo, mein Name ist Leo“"), "Hallo, mein Name ist");
  assert.equal(draftTitle("Version 1.5 ist da!"), "Version 1.5 ist da");
  assert.equal(draftTitle("今天很好。我去了公园"), "今天很好");
  assert.equal(draftTitle("मैंने।"), "मैंने");
  assert.equal(draftTitle("... \n!"), "");
});

test("file names work on every system", () => {
  assert.equal(safeFileName("a/b: c?"), "a_b_ c_");
  assert.equal(safeFileName(" Größe 😀. "), "Größe 😀");
  assert.equal(safeFileName("..."), "_");
  assert.equal(safeFileName("con"), "_con");
  assert.equal(safeFileName("Aux.old"), "_Aux.old");
  assert.equal(safeFileName("Contact"), "Contact");
  const names = new UniqueNames();
  assert.deepEqual([names.next("A"), names.next("a"), names.next("A (2)")], ["A", "a (2)", "A (2) (2)"]);
});
