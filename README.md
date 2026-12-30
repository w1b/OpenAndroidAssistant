<h1><picture><source media="(prefers-reduced-motion: reduce)" srcset="docs/assets/hero-still.svg"><img src="docs/assets/hero.svg" width="100%" alt="OpenAndroidAssistant"></picture></h1>

**a FOSS replacement for Google Assistant that actually does stuff**, built for GrapheneOS and other de-Googled phones. the orange guy is called Yap, by the way.

- 🤯 Runs fully on your phone with a local model (LFM3 Omni) and native audio in, and it's actually fast
- 😇 Privacy-first. Stuff that does need the internet (weather, maps, etc.) uses libre services by default, and you can turn any of it off
- 😱 Texts, calls, calendar, alarms, timers, weather, directions, music, web search, and a lot more
- 🫡 You control every tool: if it just runs, asks you first, works from the lock screen, or is off completely
- 🥶 (Custom) wake words through [LibreWakeWord](https://github.com/w1b/LibreWakeWord)

> [!WARNING]
> this is currently **alpha**. stuff will change and break, and your settings and data might not survive updates.

> [!NOTE]
> **new in 0.1.2:** new voice (Paradee 8M)! sounds a bit better, way more performant, and it's small enough to bundle in app. [view releases](https://github.com/w1b/OpenAndroidAssistant/releases)

<p><picture><source media="(prefers-reduced-motion: reduce) and (max-width: 700px)" srcset="docs/assets/badge-yap-m-still.svg"><source media="(prefers-reduced-motion: reduce)" srcset="docs/assets/badge-yap-still.svg"><source media="(max-width: 700px)" srcset="docs/assets/badge-yap-m.svg"><img src="docs/assets/badge-yap.svg" align="top" alt="Yap inspecting the download buttons with a magnifying glass and giving them a thumbs up"></picture><br><a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/w1b/OpenAndroidAssistant"><img src="docs/assets/badge-obtainium.svg" width="247" align="top" alt="Get it on Obtainium"></a><a href="https://github.com/w1b/OpenAndroidAssistant/releases/latest"><img src="docs/assets/badge-github.svg" width="247" align="top" alt="Get it on GitHub"></a></p>

<picture><source media="(prefers-reduced-motion: reduce) and (max-width: 700px) and (prefers-color-scheme: dark)" srcset="docs/assets/demo-m-dark-still.svg"><source media="(prefers-reduced-motion: reduce) and (max-width: 700px)" srcset="docs/assets/demo-m-light-still.svg"><source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="docs/assets/demo-dark-still.svg"><source media="(prefers-reduced-motion: reduce)" srcset="docs/assets/demo-light-still.svg"><source media="(max-width: 700px) and (prefers-color-scheme: dark)" srcset="docs/assets/demo-m-dark.svg"><source media="(max-width: 700px)" srcset="docs/assets/demo-m-light.svg"><source media="(prefers-color-scheme: dark)" srcset="docs/assets/demo-dark.svg"><img src="docs/assets/demo-light.svg" width="100%" alt="You say the wake word and ask Yap to text Harold. He asks first, you say yep, and it shows up on Harold's lock screen."></picture>

<h3><picture><source media="(prefers-reduced-motion: reduce) and (max-width: 700px)" srcset="docs/assets/local-m-still.svg"><source media="(prefers-reduced-motion: reduce)" srcset="docs/assets/local-still.svg"><source media="(max-width: 700px)" srcset="docs/assets/local-m.svg"><img src="docs/assets/local.svg" width="100%" alt="all of it runs on your phone"></picture></h3>

put your phone in airplane mode and he still works. your voice, your texts, your contacts and your conversation history stay fully private and local.

it's also not the slow kind of local:

| on a Pixel 8a | |
|:--|:--|
| loading the model | **3 seconds** (more like 20 the very first time) |
| you stop talking → he starts talking | **about 2 seconds** |
| turning speech into text | **under half a second** |
| all the downloads together | **about 2 GB** |

he naps while the model loads and the snore bubble is the loading bar. you can also keep it loaded so he's always ready.

some things obviously need the internet. those go to open source services by default, none of them need an account or a key, and you can point most of them at your own server:

| | by default | or |
|:--|:--|:--|
| weather | [Open-Meteo](https://github.com/open-meteo/open-meteo) | |
| places | [OpenStreetMap](https://www.openstreetmap.org) (Nominatim) | your own Nominatim, Google Places |
| reading a web page | [Jina Reader](https://github.com/jina-ai/reader) | your own Jina or Firecrawl |
| web search | off until you pick one | your own [SearXNG](https://github.com/searxng/searxng), Tavily |

<h3><picture><source media="(prefers-reduced-motion: reduce) and (max-width: 700px)" srcset="docs/assets/strip-call-m-still.svg"><source media="(prefers-reduced-motion: reduce)" srcset="docs/assets/strip-call-still.svg"><source media="(max-width: 700px)" srcset="docs/assets/strip-call-m.svg"><img src="docs/assets/strip-call.svg" width="100%" alt="wake him up"></picture></h3>

<p align="center">
<picture><source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="docs/assets/summon-wake-dark-still.svg"><source media="(prefers-reduced-motion: reduce)" srcset="docs/assets/summon-wake-light-still.svg"><source media="(prefers-color-scheme: dark)" srcset="docs/assets/summon-wake-dark.svg"><img src="docs/assets/summon-wake-light.svg" width="270" alt="Say the wake word, using LibreWakeWord (requires Shizuku/ADB for now)"></picture>
<picture><source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="docs/assets/summon-swipe-dark-still.svg"><source media="(prefers-reduced-motion: reduce)" srcset="docs/assets/summon-swipe-light-still.svg"><source media="(prefers-color-scheme: dark)" srcset="docs/assets/summon-swipe-dark.svg"><img src="docs/assets/summon-swipe-light.svg" width="270" alt="Swipe up from a bottom corner, Android's own assistant gesture"></picture>
<picture><source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="docs/assets/summon-tile-dark-still.svg"><source media="(prefers-reduced-motion: reduce)" srcset="docs/assets/summon-tile-light-still.svg"><source media="(prefers-color-scheme: dark)" srcset="docs/assets/summon-tile-dark.svg"><img src="docs/assets/summon-tile-light.svg" width="270" alt="Or tap the quick settings tile"></picture>
</p>

it's a full Google Assistant replacement, so calling him works the same way. the wake word can be any [microWakeWord](https://github.com/kahrendt/microWakeWord) model, and [LibreWakeWord](https://github.com/w1b/LibreWakeWord) runs it on the same low-power chip that "Hey Google" uses, so the mic isn't running all day.

LibreWakeWord needs Shizuku/ADB because Android doesn't let normal apps use that chip. the EU is [making Google open it up](https://digital-markets-act.ec.europa.eu/businesses-portal/interoperability/alphabet-specification-proceedings-interoperability-ai-services_en) by August 2027, so hopefully that part goes away.

<h3><picture><source media="(prefers-reduced-motion: reduce) and (max-width: 700px)" srcset="docs/assets/strip-stuff-m-still.svg"><source media="(prefers-reduced-motion: reduce)" srcset="docs/assets/strip-stuff-still.svg"><source media="(max-width: 700px)" srcset="docs/assets/strip-stuff-m.svg"><img src="docs/assets/strip-stuff.svg" width="100%" alt="stuff he can do"></picture></h3>

<p align="center">
<picture><source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="docs/assets/ask-jacket-dark-still.svg"><source media="(prefers-reduced-motion: reduce)" srcset="docs/assets/ask-jacket-light-still.svg"><source media="(prefers-color-scheme: dark)" srcset="docs/assets/ask-jacket-dark.svg"><img src="docs/assets/ask-jacket-light.svg" width="270" alt="Do I need a jacket today? Yes. And the umbrella."></picture>
<picture><source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="docs/assets/ask-pasta-dark-still.svg"><source media="(prefers-reduced-motion: reduce)" srcset="docs/assets/ask-pasta-light-still.svg"><source media="(prefers-color-scheme: dark)" srcset="docs/assets/ask-pasta-dark.svg"><img src="docs/assets/ask-pasta-light.svg" width="270" alt="Pasta timer, nine minutes."></picture>
<picture><source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="docs/assets/ask-luke-dark-still.svg"><source media="(prefers-reduced-motion: reduce)" srcset="docs/assets/ask-luke-light-still.svg"><source media="(prefers-color-scheme: dark)" srcset="docs/assets/ask-luke-dark.svg"><img src="docs/assets/ask-luke-light.svg" width="270" alt="Text Luke I'm outside. Which Luke? You have two."></picture>
<picture><source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="docs/assets/ask-octopus-dark-still.svg"><source media="(prefers-reduced-motion: reduce)" srcset="docs/assets/ask-octopus-light-still.svg"><source media="(prefers-color-scheme: dark)" srcset="docs/assets/ask-octopus-dark.svg"><img src="docs/assets/ask-octopus-light.svg" width="270" alt="How many hearts does an octopus have? Three."></picture>
<picture><source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="docs/assets/ask-tomorrow-dark-still.svg"><source media="(prefers-reduced-motion: reduce)" srcset="docs/assets/ask-tomorrow-light-still.svg"><source media="(prefers-color-scheme: dark)" srcset="docs/assets/ask-tomorrow-dark.svg"><img src="docs/assets/ask-tomorrow-light.svg" width="270" alt="What's tomorrow look like? Standup at nine, dentist at four."></picture>
<picture><source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="docs/assets/ask-john-dark-still.svg"><source media="(prefers-reduced-motion: reduce)" srcset="docs/assets/ask-john-light-still.svg"><source media="(prefers-color-scheme: dark)" srcset="docs/assets/ask-john-dark.svg"><img src="docs/assets/ask-john-light.svg" width="270" alt="Where am I meeting John? The taco place, at one."></picture>
</p>

he pulls out a different thing for each tool, so you can see what he's doing without reading anything. here's all of it:

<table>
<tr><td width="25%" valign="top"><img src="docs/assets/prop-envelope.svg" width="44" alt=""><br><b>texts</b><br>read and send</td><td width="25%" valign="top"><img src="docs/assets/prop-phone.svg" width="44" alt=""><br><b>calls</b><br>a contact, a place, or a number you say</td><td width="25%" valign="top"><img src="docs/assets/prop-calendar.svg" width="44" alt=""><br><b>calendar</b><br>find, add and change events</td><td width="25%" valign="top"><img src="docs/assets/prop-contact.svg" width="44" alt=""><br><b>contacts</b><br>numbers and addresses</td></tr>
<tr><td width="25%" valign="top"><img src="docs/assets/prop-alarm.svg" width="44" alt=""><br><b>alarms</b><br>set, change, turn off</td><td width="25%" valign="top"><img src="docs/assets/prop-stopwatch.svg" width="44" alt=""><br><b>timers</b><br>add time, pause, resume</td><td width="25%" valign="top"><img src="docs/assets/prop-bell.svg" width="44" alt=""><br><b>reminders</b><br>plus reading your notifications</td><td width="25%" valign="top"><img src="docs/assets/prop-note.svg" width="44" alt=""><br><b>notes</b><br>save them, find them later</td></tr>
<tr><td width="25%" valign="top"><img src="docs/assets/prop-map.svg" width="44" alt=""><br><b>places</b><br>opening hours, directions, "where am i"</td><td width="25%" valign="top"><img src="docs/assets/prop-glass.svg" width="44" alt=""><br><b>web</b><br>search it, read a page</td><td width="25%" valign="top"><img src="docs/assets/prop-umbrella.svg" width="44" alt=""><br><b>weather</b><br>hour by hour, anywhere</td><td width="25%" valign="top"><img src="docs/assets/prop-music.svg" width="44" alt=""><br><b>music</b><br>play, pause, skip, "what song is this"</td></tr>
<tr><td width="25%" valign="top"><img src="docs/assets/prop-apps.svg" width="44" alt=""><br><b>apps</b><br>open any app by name</td><td width="25%" valign="top"><img src="docs/assets/prop-torch.svg" width="44" alt=""><br><b>flashlight</b><br>on and off</td><td width="25%" valign="top"><img src="docs/assets/prop-switch.svg" width="44" alt=""><br><b>phone settings</b><br>volume, brightness, or open the right page</td><td width="25%" valign="top"><img src="docs/assets/prop-moon.svg" width="44" alt=""><br><b>do not disturb</b><br>on and off</td></tr>
</table>

<h3><picture><source media="(prefers-reduced-motion: reduce) and (max-width: 700px) and (prefers-color-scheme: dark)" srcset="docs/assets/card-m-dark-still.svg"><source media="(prefers-reduced-motion: reduce) and (max-width: 700px)" srcset="docs/assets/card-m-light-still.svg"><source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="docs/assets/card-dark-still.svg"><source media="(prefers-reduced-motion: reduce)" srcset="docs/assets/card-light-still.svg"><source media="(max-width: 700px) and (prefers-color-scheme: dark)" srcset="docs/assets/card-m-dark.svg"><source media="(max-width: 700px)" srcset="docs/assets/card-m-light.svg"><source media="(prefers-color-scheme: dark)" srcset="docs/assets/card-dark.svg"><img src="docs/assets/card-light.svg" width="100%" alt="he asks first"></picture></h3>

texting, calling and changing your calendar wait for a yes by default. say it or tap it. what's on the card comes from the app and not from the model, so what you read is exactly what gets sent. if you say "no, make it twenty minutes" he fixes it and asks again.

<picture><source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="docs/assets/tools-dark-still.svg"><source media="(prefers-reduced-motion: reduce)" srcset="docs/assets/tools-light-still.svg"><source media="(prefers-color-scheme: dark)" srcset="docs/assets/tools-dark.svg"><img src="docs/assets/tools-light.svg" width="300" alt="The Tools page: every tool with its own setting, and whether it works while locked" align="right"></picture>

#### it's your call for every tool

you can set each tool to:

- ⚡ **runs right away**, the default for stuff like timers, weather and the flashlight
- 💬 **asks, voice or tap**, the default for texts, calls and calendar changes
- 👆 **asks, tap only**, so nobody else in the room can say yes for you
- 🔒 **asks, tap and fingerprint**, so nobody holding your phone can either
- 🚫 **not allowed**, so the model can't use it at all. he'll tell you it's off if you ask

you can also control whether it works while your phone is locked. anything that could leak private stuff from the lock screen shows a warning if you turn that on.

<br clear="right">

<h3><picture><source media="(prefers-reduced-motion: reduce) and (max-width: 700px)" srcset="docs/assets/strip-brain-m-still.svg"><source media="(prefers-reduced-motion: reduce)" srcset="docs/assets/strip-brain-still.svg"><source media="(max-width: 700px)" srcset="docs/assets/strip-brain-m.svg"><img src="docs/assets/strip-brain.svg" width="100%" alt="use a bigger brain"></picture></h3>

the on-device model is good at everyday stuff like the things up there. if you want something smarter and don't mind your requests leaving your phone, you can swap just the brain.

<h4><picture><source media="(prefers-reduced-motion: reduce) and (max-width: 700px)" srcset="docs/assets/brain-cloud-m-still.svg"><source media="(prefers-reduced-motion: reduce)" srcset="docs/assets/brain-cloud-still.svg"><source media="(max-width: 700px)" srcset="docs/assets/brain-cloud-m.svg"><img src="docs/assets/brain-cloud.svg" width="100%" alt="cloud models"></picture></h4>

add an OpenRouter or OpenAI key and pick from hundreds of models. right now **Muse Ember 1.1** on high reasoning is a great pick. it's fast, it's really cheap, and it takes audio directly.

models that take audio hear your actual voice instead of a transcript, so they don't trip over names. the TTS still runs on your phone either way. if you lose signal, he can switch to the on-device model by himself (it's a setting).

<h4><picture><source media="(prefers-reduced-motion: reduce) and (max-width: 700px)" srcset="docs/assets/brain-live-m-still.svg"><source media="(prefers-reduced-motion: reduce)" srcset="docs/assets/brain-live-still.svg"><source media="(max-width: 700px)" srcset="docs/assets/brain-live-m.svg"><img src="docs/assets/brain-live.svg" width="100%" alt="realtime models"></picture></h4>

GPT-Live 1.2 is full realtime voice, so you can talk over him and change your mind halfway through a sentence. needs an OpenAI key. tap him to mute your mic: he covers his eyes, because his eyes are the mic level.

<h3><picture><source media="(prefers-reduced-motion: reduce) and (max-width: 700px)" srcset="docs/assets/strip-get-m-still.svg"><source media="(prefers-reduced-motion: reduce)" srcset="docs/assets/strip-get-still.svg"><source media="(max-width: 700px)" srcset="docs/assets/strip-get-m.svg"><img src="docs/assets/strip-get.svg" width="100%" alt="ok i want one"></picture></h3>

1. add it to [Obtainium](https://obtainium.imranr.dev/) with <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/w1b/OpenAndroidAssistant">this link</a> so it updates itself, or grab the [apk](https://github.com/w1b/OpenAndroidAssistant/releases/latest)
2. download the on-device model, or add an API key
3. make him your default assistant for the swipe, add his quick settings tile, or set up a wake word with [LibreWakeWord](https://github.com/w1b/LibreWakeWord)

you need android 13 or newer, and a reasonably fast phone if you want to run the model on it (it's optimized for Pixels).

<details><summary>check that the apk is really mine</summary>

compare it with this in [AppVerifier](https://github.com/soupslurpr/AppVerifier):

```
org.openandroidassistant.app
F4:4A:7F:2E:AE:F5:C4:7C:C8:35:D5:F9:C8:D7:81:42:56:2A:EB:09:0A:77:38:13:4C:B2:48:FD:83:F7:1D:1F
```

</details>

<h3><picture><source media="(prefers-reduced-motion: reduce) and (max-width: 700px)" srcset="docs/assets/strip-thanks-m-still.svg"><source media="(prefers-reduced-motion: reduce)" srcset="docs/assets/strip-thanks-still.svg"><source media="(max-width: 700px)" srcset="docs/assets/strip-thanks-m.svg"><img src="docs/assets/strip-thanks.svg" width="100%" alt="huge thanks to"></picture></h3>

<p align="center"><a href="https://huggingface.co/LiquidAI/LFM3-Omni-2B"><picture><source media="(max-width: 700px)" srcset="docs/assets/credit-lfm-m.svg"><img src="docs/assets/credit-lfm.svg" align="middle" alt="brain: LFM3 Omni by Liquid AI"></picture></a>&nbsp;<picture><source media="(max-width: 700px)" srcset="docs/assets/credit-gap-m.svg"><img src="docs/assets/credit-gap.svg" align="middle" alt=""></picture> <a href="https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3"><picture><source media="(max-width: 700px)" srcset="docs/assets/credit-parakeet-m.svg"><img src="docs/assets/credit-parakeet.svg" align="middle" alt="ears: Parakeet by NVIDIA"></picture></a>&nbsp;<picture><source media="(max-width: 700px)" srcset="docs/assets/credit-gap-m.svg"><img src="docs/assets/credit-gap.svg" align="middle" alt=""></picture> <a href="https://github.com/sahilmahendrakar/paradee"><picture><source media="(max-width: 700px)" srcset="docs/assets/credit-paradee-m.svg"><img src="docs/assets/credit-paradee.svg" align="middle" alt="voice: Paradee by Sahil Mahendrakar"></picture></a>&nbsp;<picture><source media="(max-width: 700px)" srcset="docs/assets/credit-gap-m.svg"><img src="docs/assets/credit-gap.svg" align="middle" alt=""></picture> <a href="https://huggingface.co/hexgrad/Kokoro-82M"><picture><source media="(max-width: 700px)" srcset="docs/assets/credit-kokoro-m.svg"><img src="docs/assets/credit-kokoro.svg" align="middle" alt="voice teacher: Kokoro by hexgrad"></picture></a>&nbsp;<picture><source media="(max-width: 700px)" srcset="docs/assets/credit-gap-m.svg"><img src="docs/assets/credit-gap.svg" align="middle" alt=""></picture> <a href="https://github.com/kahrendt/microWakeWord"><picture><source media="(max-width: 700px)" srcset="docs/assets/credit-microwakeword-m.svg"><img src="docs/assets/credit-microwakeword.svg" align="middle" alt="wake word: microWakeWord by Kevin Ahrendt"></picture></a>&nbsp;<picture><source media="(max-width: 700px)" srcset="docs/assets/credit-gap-m.svg"><img src="docs/assets/credit-gap.svg" align="middle" alt=""></picture> <a href="https://github.com/snakers4/silero-vad"><picture><source media="(max-width: 700px)" srcset="docs/assets/credit-silero-m.svg"><img src="docs/assets/credit-silero.svg" align="middle" alt="manners: Silero VAD by Silero Team"></picture></a>&nbsp;<picture><source media="(max-width: 700px)" srcset="docs/assets/credit-gap-m.svg"><img src="docs/assets/credit-gap.svg" align="middle" alt=""></picture> <a href="https://github.com/ggml-org/llama.cpp"><picture><source media="(max-width: 700px)" srcset="docs/assets/credit-llamacpp-m.svg"><img src="docs/assets/credit-llamacpp.svg" align="middle" alt="runs the brain: llama.cpp by ggml"></picture></a>&nbsp;<picture><source media="(max-width: 700px)" srcset="docs/assets/credit-gap-m.svg"><img src="docs/assets/credit-gap.svg" align="middle" alt=""></picture> <a href="https://github.com/k2-fsa/sherpa-onnx"><picture><source media="(max-width: 700px)" srcset="docs/assets/credit-sherpa-m.svg"><img src="docs/assets/credit-sherpa.svg" align="middle" alt="runs the ears: sherpa-onnx by k2-fsa"></picture></a>&nbsp;<picture><source media="(max-width: 700px)" srcset="docs/assets/credit-gap-m.svg"><img src="docs/assets/credit-gap.svg" align="middle" alt=""></picture></p>

<sub>[AGPL-3.0](LICENSE) · [third party stuff](THIRD_PARTY_NOTICES) · screenshots stuff: map from [Organic Maps](https://organicmaps.app), © OpenStreetMap contributors, and pages from Wikipedia, Wikibooks and Wikivoyage, CC BY-SA</sub>
