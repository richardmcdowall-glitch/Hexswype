# HexSwipe

Typewise-style hexagon keyboard for Android with swipe typing (English and Norwegian).

## Gestures
| Where | Gesture | Result |
|---|---|---|
| Letters | tap | letter |
| Letters | quick flick up | capital letter |
| Letters | hold | a and o: a small picker – let go for the capital, slide for å / æ (a) or ø (o); every other letter gives its capital |
| o / a | quick taps | o → oo → ø · a → aa → å → æ |
| @: key (far left of the middle row) | quick taps / hold | @ → : / a pair of speech marks with the cursor between |
| a / o | hold, then slide sideways, release | A å æ / O ø |
| Lighter grey . ? key (left of Enter, every page) | quick taps / hold | one tap . , two ? / hold and slide for ! or , |
| Letters | slide across 2+ keys | swipe-typed word |
| Delete key | tap | delete one letter (straight after an autocorrection: undo it) |
| Delete key | hold still | delete the letters after the cursor slowly, up to the end of the word; slide left (the other way) to put them back |
| Delete key | press and drag left | delete letters live, faster the further you go; drag back right in the same stroke to put them back |
| Symbol page | | all symbols, no digits (numbers come from the pad) |
| Delete key | drag up | restore the last deleted text |
| Space (yellow) | tap | space (very short or sliding brushes are ignored – switch in ⚙) |
| Colours | | lighter grey keys have something extra on hold (&() card, ! and , on the punctuation key, review on Enter); yellow = space and calculator |
| Calculator key (yellow) | tap / hold | tap: calculator – work out a sum, then Insert · hold: Ctrl (see below) |
| Right space (↔) | drag left or right | move the cursor; hold at the screen edge to keep it moving (speeds up). Hold: numbers drawn over the keys – 1 – 4 on the top row, 5 – 7 below, 8 9 in the middle row, 0 under that, with + − × / % ( ) = and a £ → € → $ key; the other keys fade. Numbers, + and − get a space either side (switch in ⚙); the . , key gives . then , on a quick second tap, and & on hold. Space or any faded key goes back to letters. Boxes that want a number open it by themselves. |
| Calculator | type =sum, e.g. =125*12 or =1500*1,25 | answer in the bar; tap it to replace the sum, or the second option to keep "sum = answer". Works with + - * / × ÷ ^ % and brackets |
| Ctrl (hold 🧮, other thumb taps a key; or hold, let go, then tap) | C X V A S T H K U E | copy, cut, paste, select all, web search, translate (detects Norwegian or English and turns it into the other; on the phone, language packs download once), highlight word (again = next word too), clipboard history (last 10), change case, spell check. Shortcut keys show their symbols; the rest fade. Ctrl stays on after you let go, so several shortcuts can follow each other; drag along ↔ to highlight text; tap a faded key (nothing is typed) or 🧮 to go back |
| ⚙ (top left) | tap | quick settings over the keys: autocorrect, check before sending, spaces round numbers, ignore space brushes; My words, Notes for Claude, all settings, guide |
| 📖 (top right) | tap | My words in the app: My details (name, address, email, phone…) offered in the bar when you type their first two letters, and learned words to add, change or remove |
| Shift | tap / double tap | next letter capital / caps lock |
| Suggestion bar | tap a word | swap the swiped word |
| Suggestion bar, left end | 🪶 tap / hold | handwriting pad (Google ML Kit, on-device) / voice typing (follows EN/NO) |
| Suggestion bar, right end | EN → NO → 😊 | which language ranks first (both are always active); 😊 = emoji: recent emoji in the bar, type a word (English or Norwegian everyday words) for matches, tap one; ▦ opens all emoji by page; tap the button again (or ABC) to go back to the keyboard |
| &() key (right of the right space) | quick taps / hold | & → ( → ) / the symbol page |
| & | anywhere | always typed with a space before and after |
| Brackets | ( [ { | close themselves; typing the closing one steps over it; ⌫ on an empty pair removes both |
| Spell check | Ctrl + E (hold 🧮, tap E) | steps through unknown words, repeated words, EN/NO mix-ups (its/it's, then/than, could of, og/å, de/dem, når/da), spacing, missing capitals, unclosed brackets/quotes: tap the fix, Skip, or + My word. Runs on the phone |
| Notes for Claude | app → 📝 | write down changes you want; Send shares them with the build number |
| Enter | hold | review word by word: the word large with its context, highlighted in the text; ✓ Accept, a suggestion, ✎ Type your own (⏎ carries on), ← Back, ✕ Done |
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
