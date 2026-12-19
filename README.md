<div align="center">

<img src="docs/assets/icon.png" width="120" alt="Rephraz icon"/>

# R E P H R A Z

**Your words, fixed — without leaving the sentence you were writing.**

*No app-switching. No copy-paste. No account. Just end your text with a trigger, and it comes back better.*

</div>

---

```
  BEFORE                                   AFTER
  ─────────────────────────────────────────────────────────────────
  sir i am sorry for late, my bus was     Sir, I apologise for the
  stuck in jam and i could not came       delay. My bus was stuck in
  in time pls understand  ?fix            traffic, so I could not
                                          arrive on time. I hope
                                          you understand.
```

<div align="center">

**That is the whole app.** Everything below is just detail.

<img src="docs/assets/demo.png" width="280" alt="?fix demo in a chat"/>
<img src="docs/assets/home.jpg" width="280" alt="Rephraz Home"/>
<img src="docs/assets/commands.jpg" width="280" alt="Rephraz Commands"/>

</div>

---

## The problem Rephraz was built for

You are in the middle of a message — to a teacher, a client, an office, a friend — and the sentence in front of you is *almost* right. The grammar is shaky. The tone is wrong. It's in Banglish and it needs to be in Bangla script.

Every other fix costs you your place: copy the text, open an AI app, paste, wait, copy the answer, come back, paste again, lose the thread of what you were saying.

**Rephraz removes the trip.** The fix happens inside the text box you were already typing in, in about a second, and your thumbs never leave the keyboard.

---

## Four things Rephraz does differently

<table>
<tr>
<td width="50%" valign="top">

### 🎯 It changes as little as possible

Most AI tools *rewrite* you. Rephraz's commands are built on the opposite rule: **keep the original sentences, facts, names, and numbers exactly the same** — only fix what is actually wrong. Your text should still sound like you on your best day, not like a different person.

</td>
<td width="50%" valign="top">

### 📊 It tells you the truth about limits

Free AI keys run out — usually silently. Rephraz's Home screen shows **exactly how many requests each model has used today, and when the limit resets.** No credits? It says "no credits" in plain words, in one attempt — it does not spin, retry in secret, or blame the network.

</td>
</tr>
<tr>
<td width="50%" valign="top">

### 🇧🇩 Bangla is a first-class citizen

`?bn` turns Roman Banglish into proper Bangla script. `?banglish` goes the other way. And one rule runs through the whole app: **Bangla in → Bangla script out.** No silent translation into English, ever.

</td>
<td width="50%" valign="top">

### 🔑 Your key, your model, your call

Rephraz starts you on one proven starter model. After that, **you** pick the model — and you can pin a different model to any single command. There is no hidden "auto" quietly shopping for models behind your back. When something fails, you see the real reason and you decide what to switch to.

</td>
</tr>
</table>

---

## See it work

**Fix it**
```
i dont no weather the class will held tommorow  ?fix
→ I don't know whether the class will be held tomorrow.
```

**Change the tone, keep the facts**
```
send me the assignment today, i need it now  ?formal
→ Please send me the assignment today. I need it at your earliest convenience.
```

**Understand something hard**
```
photosynthesis is the process by which green plants convert sunlight,
water and carbon dioxide into oxygen and glucose  ?why
→ Plants take in sunlight, water, and air — and turn them into food
  for themselves and oxygen for us.
```

**Switch the script**
```
ami kal university te jabo na, sorir valo na  ?bn
→ আমি কাল বিশ্ববিদ্যালয়ে যাব না, শরীর ভালো না।
```

---

## The commands

Rephraz's commands are organised by *what you are trying to do*, not alphabetically:

| I want to… | Commands | Example |
|---|---|---|
| **Fix what's broken** | `?fix` `?grammar` `?opt` | `i could not came ?fix` → I could not come. |
| **Say it better** | `?improve` `?rephraz` `?simple` `?expand` `?human` | `make this sound natural ?human` |
| **Change how it sounds** | `?formal` `?casual` `?frnd` `?confident` `?neutral` | `send it now ?formal` → Please send it at your earliest convenience. |
| **Make it shorter / clearer** | `?short` `?summary` `?bullet` `?key` | `long paragraph ?short` |
| **Understand it** | `?why` `?eli5` `?fact` `?debug` | `photosynthesis … ?why` → plain-words answer. |
| **Switch language** | `?bn` `?banglish` `?en` `?translate` | `ami kal jabo na ?bn` → আমি কাল যাব না। |
| **Reply to someone** | `?reply` `?ans` `?cmt` `?email` | `teacher said submit tomorrow ?reply` |
| **Think / play with it** | `?idea` `?play` `?roast` `?slang` | `birthday wish for a friend ?idea` |

Every preset can be edited or deleted. And the most powerful command is the one you write yourself:

> **Custom commands.** Give it a name, write what it should do in plain words, save. Your trigger now works in every app on your phone. Export your whole set to a file, share it, import it back — commands are yours, in a format you own.

**Local commands** need no key and no internet: undo, redo, and cutting helpers run instantly on the device.

---

## The Honest Screen

Most apps hide their limits. Rephraz puts them on the front door:

```
┌──────────────────────────────────────────────┐
│  Today's Limit                               │
│                                              │
│  gemini-3.5-flash-lite          ← your model │
│  37 requests used today                   │
│                                              │
│  Limit resets at midnight        [Switch Model]│
└──────────────────────────────────────────────┘
```

*(Illustration of the real Home card. The model name is the biggest thing on it — because that is the thing you actually need to know.)*

---

## How a fix travels

```mermaid
flowchart LR
    A["⌨️ You type<br/>text + ?fix"] --> B["♿ Accessibility<br/>service spots<br/>the trigger"]
    B --> C["☁️ Your provider<br/>Gemini · Groq ·<br/>OpenAI-compatible"]
    C --> D["✏️ Answer replaces<br/>your text in place"]
    D --> E["↩️ Undo is always<br/>one command away"]
```

Notice what is **not** in that picture: a Rephraz server. There isn't one.

---

## Privacy: three nevers

1. **Never an account.** No sign-in, no registration, no profile. You open the app and it works.
2. **Never our server.** Your text travels from your phone straight to the AI provider *you* chose. Nothing passes through us, because there is no "us" in the middle.
3. **Never silent collection.** Your keys are encrypted on your device. Your history (last 10 fixes) lives on your device and can be switched off. If usage counting is ever added, it will count *events only* — never your text — and it will have an off switch.

You don't have to trust this page. The code is open; check it.

---

## Start in three minutes

| Step | Do this | Why |
|---|---|---|
| **1** | Open Rephraz → **Keys** → paste an API key (Gemini or Groq free tier is fine) | The key is the engine. Yours, not ours. |
| **2** | Turn on **Settings → Accessibility → Rephraz** | This is how Rephraz can work inside other apps. |
| **3** | Open any app, type a sentence, end it with `?fix` + space | That's it. You're using Rephraz. |


---

## Providers

| Provider | Good for | Free key |
|---|---|---|
| **Gemini** | Bangla and everyday writing | [Google AI Studio](https://aistudio.google.com/apikey) |
| **Groq** | Fast English replies | [Groq Console](https://console.groq.com/keys) |
| **OpenAI-compatible** | Any endpoint you already use | Your provider's dashboard |

> [!NOTE]
> Some banking apps refuse to open while *any* accessibility service is on. That is an Android-level restriction, not a Rephraz bug. If your bank app blocks you, turn Rephraz off in Accessibility settings, finish your banking, then turn it back on. A few apps also draw their own text boxes; in those, Rephraz may not be able to swap the text.

## What's next

- More layout polish, from real use
- New commands only when people actually reach for them
- The same rule as today: your key, no account, no silent limits

---

<details>
<summary><b>For developers — build it, read it, fork it</b></summary>

<br/>

**Stack:** Kotlin · Jetpack Compose · Room · Android Accessibility Service · direct HTTPS to the configured provider. No backend.

**Build from source:**

```bash
git clone https://github.com/abir-bhab/Rephraz.git
cd Rephraz
./gradlew assembleDebug
# Output: app/build/outputs/apk/debug/app-debug.apk
```

Requires Android Studio (latest stable), JDK 17+, Android SDK API 36.

**Known limits, honestly:**
- A few apps draw their own text boxes instead of using Android's standard ones; in those, Rephraz may not be able to swap the text.
- AI commands need internet and a valid key; your provider's free-tier limits apply — and Rephraz will show them to you rather than hide them.
- Android only. Rephraz works through Android's Accessibility service, which iOS does not offer to third-party apps.

**Contributing:** Issues and pull requests are welcome. For a bug, include your device model, Android version, and steps to reproduce it.

</details>

## Acknowledgements

Rephraz stands on open-source work. The foundation came from SwiftSlate, and the commands, design, Bangla support, and honest limit reporting were built on top of it. Thanks to everyone who builds in the open and lets the next person start further ahead.

## License

MIT License.

---

<div align="center">

**Made to make your words pop — by Abir Hasan**

*If Rephraz saved you from one embarrassing message today, it did its job.*

</div>
