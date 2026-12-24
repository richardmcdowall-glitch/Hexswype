# HexSwipe

Typewise-style hexagon keyboard for Android with swipe typing (English and Norwegian).

## Gestures
| Where | Gesture | Result |
|---|---|---|
| Letters | tap | letter |
| Letters | quick flick up | capital letter |
| Letters | hold | numbers as on Typewise (e1 t2 y3 i4 r5 g6 u7 f8 h9 n0), ø on o, = on j |
| Letters with small characters (not numbers) | quick taps | letter → double → hold characters: o oo ø · a aa å æ · l ll ( ) · d dd + − · m mm * / · p pp " ' · j jj = |
| @: key (left of the left space) | quick taps | @ → : |
| a / p / l / d / m | hold, then slide sideways, release | å æ / " ' / ( ) / + - / * / |
| . ? ! key (left of Enter, every page) | quick taps | 1 tap . · 2 taps ? · 3 taps ! · 4 taps . again |
| Letters | slide across 2+ keys | swipe-typed word |
| Delete key | tap | delete one letter (straight after an autocorrection: undo it) |
| Delete key | press and drag left | delete letters live, faster the further you go; drag back right in the same stroke to put them back |
| Delete key | drag up | restore the last deleted text |
| Space | tap | space |
| Left space (yellow 🖍️) | press and drag | highlight word by word; hold at the screen edge to keep extending (speeds up); release opens the edit menu (a long hold also opens it). Double-tap: highlight mode – the whole keyboard is a trackpad that selects (across = letters, up/down = lines); double-tap again to finish and open the edit menu |
| Right space (↔) | drag left or right | move the cursor; hold at the screen edge to keep it moving (speeds up). Double-tap: cursor mode – the whole keyboard is a trackpad; double-tap again to finish |
| Enter | hold | emoji |
| Calculator | type =sum, e.g. =125*12 or =1500*1,25 | answer in the bar; tap it to replace the sum, or the second option to keep "sum = answer". Works with + - * / × ÷ ^ % and brackets |
| Edit menu | 📋 ✂️ 📥 🗂️ 🔍 🔠 | copy, cut, paste, clipboard history (last 10), web search, change case (lower → Title → UPPER) |
| Shift | tap / double tap | next letter capital / caps lock |
| Suggestion bar | tap a word | swap the swiped word |
| Suggestion bar, left end | 🪶 tap / hold | handwriting pad (Google ML Kit, on-device) / voice typing (follows EN/NO) |
| Suggestion bar, right end | EN / NO | which language ranks first (both are always active) |
| 0–9 key (right of the right space) | quick taps / hold | 0, 1 … 9 / number & symbol page (on the symbol pages this spot switches ¥?± page / ABC) |
| Brackets | ( [ { | close themselves; typing the closing one steps over it; ⌫ on an empty pair removes both |

Swiping passes over o for ø and a for å/æ; the suggestion bar offers the other spelling (for / før).

## Languages and learning
- EN/NO picks the language for the suggestion bar: completions, next words, autocorrect fixes and swipe alternatives. The first swipe result can be either language, and correct words in the other language are never "fixed". EN/NO also sets the voice language and English "i" → "I".
- Words you use often rank higher. Word pairs you type are learned for next-word suggestions.
- Predictions use the two words before the cursor (and sentence starts) for next-word suggestions, completions, swipe guesses and autocorrect. Your own pairs and three-word phrases are learned and outrank the starter lists after 2–3 uses.
- Starter phrases (assets/ngrams_*.txt, built by counting): English from NLTK's web text and chat corpora, the Brown corpus and Google Books' common 2- and 3-word phrases (orgtre/google-books-ngram-frequency); Norwegian from the UD Norwegian Bokmål treebank and NoReC_fine review sentences.
- After a space, ". , ! ? : ;" moves in front of the space ("word ." → "word. ").

## Autocorrect
- While you tap letters the bar shows: the fix space will make (first, bold), what you typed (in quotes if unknown), and completions.
- Space or . , ! ? : ; applies the fix. Delete straight afterwards undoes it and remembers your word.
- Not applied to ALL-CAPS words, capitalised words mid-sentence (names), words with digits, passwords, emails or web addresses.
- Turn it off in the HexSwipe app.

## Build
Every push to GitHub runs `.github/workflows/build.yml`. It builds the APK and attaches it to a new release (Releases page → HexSwipe.apk).

## Install
1. Download HexSwipe.apk on the phone and open it (allow installs from your browser when asked).
2. Open the HexSwipe app → "Turn on HexSwipe" → enable it.
3. "Choose keyboard" → HexSwipe.

The HexSwipe app has an interactive guide (assets/guide.html): 13 animated lessons with "try it" boxes and progress.

The long-press delay (150–600 ms, default 250) is set with a slider in the HexSwipe app.

Clipboard history keeps the last 10 things copied while HexSwipe is your keyboard. Anything an app marks as sensitive (passwords) is skipped.
