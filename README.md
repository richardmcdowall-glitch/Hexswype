# HexSwipe

Typewise-style hexagon keyboard for Android with swipe typing (English and Norwegian).

## Gestures
| Where | Gesture | Result |
|---|---|---|
| Letters | tap | letter |
| Letters | quick flick up | capital letter |
| Letters | hold | ø on o, å/æ on a (slide); every other letter gives its capital |
| o / a | quick taps | o → oo → ø · a → aa → å → æ |
| @: key (far left of the middle row) | quick taps | @ → : |
| a | hold, then slide sideways, release | å / æ |
| Lighter grey . , ! key (left of Enter, every page) | quick taps / hold | . → , → ! / ? |
| Letters | slide across 2+ keys | swipe-typed word |
| Delete key | tap | delete one letter (straight after an autocorrection: undo it) |
| Delete key | press and drag left | delete letters live, faster the further you go; drag back right in the same stroke to put them back |
| Delete key | drag up | restore the last deleted text |
| Space (yellow) | tap | space |
| Colours | | lighter grey keys have something extra on hold (( ) " card, ? on the punctuation key, emoji on Enter – Enter shows a small 😊); yellow = space and calculator |
| Calculator key (yellow) | tap / hold | tap: floating number pad in phone order (1 2 3 at the top; , tapped twice gives & ) that types digits and + − × ÷ into your text with a space before and after · hold: calculator mode, which works out a sum, then Insert ⤓. Drag the display to move it |
| Right space (↔) | drag left or right | move the cursor; hold at the screen edge to keep it moving (speeds up). Hold: edit menu. Double-tap: cursor mode – the whole keyboard is a trackpad; double-tap again to finish |
| Enter | hold | emoji |
| Calculator | type =sum, e.g. =125*12 or =1500*1,25 | answer in the bar; tap it to replace the sum, or the second option to keep "sum = answer". Works with + - * / × ÷ ^ % and brackets |
| Edit menu (hold ↔) | 📋 ✂️ 📥 🗂️ ▦ 🔍 🔠 ✓ | copy, cut, paste, clipboard history (last 10), select all, web search, change case (lower → Title → UPPER), spell check |
| Shift | tap / double tap | next letter capital / caps lock |
| Suggestion bar | tap a word | swap the swiped word |
| Suggestion bar, left end | 🪶 tap / hold | handwriting pad (Google ML Kit, on-device) / voice typing (follows EN/NO) |
| Suggestion bar, right end | EN / NO | which language ranks first (both are always active) |
| ( ) " key (right of the right space) | quick taps / hold | ( → ) → " / floating card with brackets, quotes, « », # € £ and a link to all symbols |
| & | anywhere | always typed with a space before and after |
| Brackets | ( [ { | close themselves; typing the closing one steps over it; ⌫ on an empty pair removes both |
| Spell check | ✓ in the edit menu (hold ↔) | steps through unknown words, repeated words, EN/NO mix-ups (its/it's, then/than, could of, og/å, de/dem, når/da), spacing, missing capitals, unclosed brackets/quotes: tap the fix, Skip, or + My word. Runs on the phone |
| Enter where it sends | tap | checks spelling first if anything looks wrong; tap ⏎ again to send anyway (switch off in settings) |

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
