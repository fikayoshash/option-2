# Chess Sidekick for Android

Reads the chess board from your screen, suggests the next move with Stockfish, and warns you
when your position drifts toward a state where a win is out of reach.

## Build it
1. Install Android Studio (current version).
2. File > Open, choose this folder (ChessSidekickAndroid). Let it sync. If it offers to upgrade
   Gradle or the Android plugin, accept.
3. Plug in your phone with USB debugging on and press Run. Or Build > Build APK(s) and
   install the APK from app/build/outputs/apk/debug/.

## Use it
1. Open the app, tap "1. Allow drawing over other apps", then "2. Start" and accept the capture prompt.
2. Open your chess app (portrait). A small pill sits at the top of the screen. Tap it to open the full panel (reading pauses while it is open). Tap Frame board, drag a square over the
   8x8 board, nudge it until the grid lines match, then Done. 
3. Start a new game so the pieces are on their starting squares and tap Learn pieces.
   This is saved for next time. It needs doing again if you change the board theme or piece set.
4. Close the panel (tap the pill again). The pill shows the best move and eval, and turns amber, then red, as the win slips away. Turn on "Arrow on board" to draw the move
   over the real board. The arrow blinks off for a moment while the app reads the board.
5. "I play White/Black" sets whose win it protects. "Warn earlier/later" moves the alert line.

## Offline use
The page loads chess.js and Stockfish from a CDN the first time. To bundle them, drop
chess.min.js (chess.js 0.10.3) and stockfish.js (stockfish.js 10, the asm.js build) into
app/src/main/assets/ and rebuild. The page tries those files first.

## Notes
- Chess sites ban engine help in live games against people. Use it for practice, bots, analysis.
- Android asks for screen capture permission every time you start the service.
- Portrait only. If you rotate the phone, frame the board again.
