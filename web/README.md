# Vanish for the browser

Keep typing until you reach your goal. Stop for five seconds and everything is erased.

`../docs/index.html` is the whole app in one file. It works by double-click, without a server or a connection.
GitHub Pages serves the top-level `docs` folder of the `main` branch, so a push with a new build updates the website. Over HTTPS it can then also be installed.

    npm install
    npm run build      # writes ../docs
    npm run check      # types
    npm test           # rules, storage, encryption, exports
    npm run e2e        # drives the built page in Chromium, needs Playwright
    npm run generate   # takes texts and icons from the Android project in ../android again

## How drafts are stored

`src/store.ts` works on plain files, either in a folder on the computer or in the browser's database:

- `Draft.txt` and `Folder/Draft.txt` are drafts. The files are in charge, so outside changes count.
- `Folder/vanish.key` and `Folder/<id>.enc` belong to a folder with a password. Without the key file, its drafts are lost.
- `vanish-index.json` holds creation times and full names. It can be rebuilt.

Exports have the same format as in the Android app.
