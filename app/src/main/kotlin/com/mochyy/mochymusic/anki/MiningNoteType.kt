// MiningNoteType.kt
// the "Mochy Lyrics Mining" note type made in AnkiDroid the first time a word is added: its fields and one card.
// front: the lyric line with the word in bold, readings hidden until the line is tapped or hovered.
// back: the cover, the word with its reading and pitch accent, the meaning, the translation, the sung line and where it's from

package com.mochyy.mochymusic.anki

object MiningNoteType {
    const val Name = "Mochy Lyrics Mining"
    const val CardName = "Lyric line"

    /** in this order in every note; Word comes first because AnkiDroid's duplicate check only looks at the first field */
    val Fields = listOf(
        "Word",
        "WordReading",
        "DictionaryForm",
        "Meaning",
        "PartOfSpeech",
        "PitchAccent",
        "Frequency",
        "Sentence",
        "SentenceFurigana",
        "SentenceTranslation",
        "SentenceAudio",
        "Picture",
        "Song",
        "Artist",
        "Album",
        "Timestamp",
        "Source",
    )

    // the colour Mochy took from the cover sits on the bold word (data-accent), this hands it to the whole card as --accent;
    // tapping the line shows or hides its readings, on a computer hovering does the same through the css
    private const val CardScript = """<script>
(function () {
  var card = document.querySelector('.mochy');
  if (!card) return;
  var marked = card.querySelector('[data-accent]');
  var accent = marked && marked.getAttribute('data-accent');
  if (accent && /^#[0-9A-Fa-f]{6}$/.test(accent)) card.style.setProperty('--accent', accent);
  var line = card.querySelector('.line');
  if (line && !line.classList.contains('show') && !line.dataset.tap) {
    line.dataset.tap = '1';
    line.addEventListener('click', function () { line.classList.toggle('show'); });
  }
})();
</script>"""

    val Front = """<div class="mochy">
  <div class="song-tag">{{Song}} · {{Artist}}</div>
  <div class="line">{{#SentenceFurigana}}{{SentenceFurigana}}{{/SentenceFurigana}}{{^SentenceFurigana}}{{Sentence}}{{/SentenceFurigana}}</div>
  <div class="hint">tap the line for readings</div>
</div>
$CardScript"""

    val Back = """<div class="mochy">
  <div class="song-tag">{{Song}} · {{Artist}}</div>
  <div class="line show">{{#SentenceFurigana}}{{SentenceFurigana}}{{/SentenceFurigana}}{{^SentenceFurigana}}{{Sentence}}{{/SentenceFurigana}}</div>
  {{#SentenceTranslation}}<div class="translation">{{SentenceTranslation}}</div>{{/SentenceTranslation}}
  <div class="audio">{{SentenceAudio}}</div>
  <hr id="answer">
  <div class="word-row">
    {{#Picture}}<div class="cover">{{Picture}}</div>{{/Picture}}
    <div class="word-box">
      <div class="word">{{Word}}</div>
      {{#WordReading}}<div class="reading">{{WordReading}}</div>{{/WordReading}}
      {{#PitchAccent}}<div class="pitch-row">{{PitchAccent}}</div>{{/PitchAccent}}
    </div>
  </div>
  <div class="chips">
    {{#PartOfSpeech}}<span class="chip">{{PartOfSpeech}}</span>{{/PartOfSpeech}}
    {{#Frequency}}<span class="chip freq">{{Frequency}}</span>{{/Frequency}}
  </div>
  <div class="meaning">{{Meaning}}</div>
  <div class="source">
    {{Song}} — {{Artist}}{{#Album}} · {{Album}}{{/Album}}{{#Timestamp}} · {{Timestamp}}{{/Timestamp}}
    {{#Source}}<br><a href="{{Source}}">Listen on YouTube Music</a>{{/Source}}
  </div>
</div>
$CardScript"""

    /** the first line marks the design's version, a note type made by an older Mochy is brought up to date when its css differs */
    val Css = """/* mochy lyrics mining, card design 2 */
.card {
  font-family: "Noto Sans JP", "Hiragino Sans", "Yu Gothic", sans-serif;
  background: #15121a;
  color: #f2eef6;
  text-align: center;
  margin: 0;
}
.mochy { --accent: #ff7eb6; max-width: 640px; margin: 0 auto; padding: 24px 18px 32px; }
.song-tag { font-size: 13px; color: #a79fb3; letter-spacing: .3px; margin-bottom: 18px; }
.line { font-size: 30px; line-height: 2.1; cursor: pointer; }
.line b { color: var(--accent); font-weight: 800; }
.line rt { font-size: 50%; color: color-mix(in srgb, var(--accent) 45%, #ffffff); visibility: hidden; }
.line.show rt, .line:hover rt { visibility: visible; }
.hint { font-size: 12px; color: #6f6878; margin-top: 10px; }
.translation { font-size: 17px; color: #cfc6da; margin-top: 8px; font-style: italic; }
.audio { margin-top: 10px; }
hr#answer { border: none; border-top: 1px solid #3a3342; margin: 22px 0; }
.word-row { display: flex; align-items: center; justify-content: center; gap: 18px; text-align: left; }
.cover img { width: 112px; height: 112px; object-fit: cover; border-radius: 18px; box-shadow: 0 6px 22px rgba(0,0,0,.45); }
.word { font-size: 40px; font-weight: 700; line-height: 1.2; }
.reading { font-size: 19px; color: color-mix(in srgb, var(--accent) 80%, #ffffff); }
.pitch-row { margin-top: 6px; }
.pitch { display: inline-block; margin-right: 12px; font-size: 17px; }
.pitch .mora { display: inline-block; padding: 2px 1px 0; border-top: 2px solid transparent; }
.pitch .hi { border-top-color: var(--accent); }
.pitch .drop { border-right: 2px solid var(--accent); }
.pitch .num { color: var(--accent); font-size: 13px; margin-left: 4px; }
.chips { margin: 16px 0 6px; }
.chip { display: inline-block; background: color-mix(in srgb, var(--accent) 22%, transparent); color: color-mix(in srgb, var(--accent) 60%, #ffffff); border-radius: 999px; padding: 3px 12px; margin: 3px; font-size: 13px; }
.meaning { text-align: left; font-size: 17px; line-height: 1.55; margin-top: 12px; }
.meaning ol { padding-left: 24px; margin: 6px 0; }
.meaning li { margin: 4px 0; }
.meaning .tag { display: inline-block; background: rgba(255,255,255,.08); color: #c9b8d9; border-radius: 999px; padding: 1px 9px; margin: 2px 3px 2px 0; font-size: 12px; }
.meaning .ex { border-left: 3px solid var(--accent); padding-left: 10px; margin: 6px 0 6px 4px; }
.meaning .ex .ja { font-size: 16px; }
.meaning .ex .en { font-size: 14px; color: #a79fb3; }
.meaning .note { font-size: 14px; color: #a79fb3; }
.meaning .r { font-size: 65%; color: #a79fb3; vertical-align: super; }
.source { font-size: 13px; color: #8a8294; margin-top: 22px; line-height: 1.6; }
.source a { color: var(--accent); text-decoration: none; }"""
}
