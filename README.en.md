# AetherEvolve

[简体中文](README.md) ｜ English

> An open-source agent that tries to make “getting better at getting better” an ordinary, daily fact.  
> This is very early work. There is no stable release or installable package yet. Think of this page as a blueprint laid out on the table.

## Where it comes from

Some projects begin with a pitch deck. This one began in a bank data center, on an intranet, with a configuration file nobody dared to touch.

It is a best practice from the intranet of a bank data center in one of China’s directly-administered municipalities, rebuilt here in the open. The place had many servers, many applications, many environments, and a great deal of hard-won knowledge about which configuration should talk to which database — knowledge that used to pass from person to person, by word of mouth. Then a small, clumsy Spring Boot tool learned to read the comments inside those files and set the right switches. Packaging and deployment stopped being a guessing game. We called it **AutoPackage**.

That was only the beginning. It learned to upload, run, and restart itself. It learned to hand its tools to other agents. It learned to talk with people through its own page, to remember, to wait, to break a job down and climb back up when it fell. Then came a second self watching the first, then teammates, then a task graph stretching across machines.

And one day we noticed that we could no longer keep up with how fast it was changing itself.

That is where AetherEvolve comes from.

No code or document from the intranet is brought out. Every line here is written fresh in public, from the memory of that road. AutoPackage is the unnumbered prologue. The real AetherEvolve starts at **`0.0.1.0`**.

## What it is trying to become

AetherEvolve is not another chat window. It is an attempt to turn **Recursive Self-Improvement (RSI)** from an abbreviation in papers into something that happens on real servers, on real days.

It should be able to see its own weak spots, propose a change, write it, test it, prove it has not broken what already worked, and then upgrade itself. If something goes wrong, it rolls back; when the fix is good, it rises again. It should be able to call new agent helpers into being when a task needs them — different trades, different versions, summoned for the work and sent home when it is done. Farther out, it should cross operating-system borders, so that Linux, Windows, and more devices can lend one another strength without pretending their differences do not exist.

We are in no hurry to shout that we have arrived. We would rather walk, and leave a mark at every step:

- **`1.0.0.0` — self-evolution, end to end.** *I recast myself — and dare to make a new heaven.*
- **`2.0.0.0` — captains and self-propagating teammates.** A captain plans and coordinates; teammates come when needed and return when the work is done.
- **`3.0.0.0` — cross-platform collaboration.** Not “my server” anymore, but machines and systems that can call on and look after one another.

Between those marks lie many small versions. Each carries one theme, its own real acceptance tests, and its own line of poetry in Chinese and English. Those lines are not trophies for a bigger number. They are marks left at places we actually walked through. **No version is nobler than another.** Someone may need only MCP and a minimal ReAct loop, and stop there; that version can be their starting point. Someone else may pick up a branch halfway and track only its fixes. Both are welcome.

We start with **Linux servers**. Java and Python stand as equal reference and demonstration implementations. Rust is reserved for major milestones, where a smaller, lighter package matters. OpenAI protocol is the official starting point; more protocols, platforms, and languages are left open to the people who want to build them. You do not have to believe the whole map at once. One module, one idea, is enough to begin.

## How we are building it

- **Small steps, each one checked.** Keep every step narrow enough to finish, and let reproducible acceptance tests speak. No adjective stands in for a reading; nothing is called done before it is.
- **Whatever can vary should be configurable and replaceable.** Loop limits, step counts, budgets, heartbeats, replicas, routing, and operating profiles live in configuration. The same program can run quietly on a modest machine or push much harder in pre-production and production modes.
- **Plugins first, but never at the mercy of a plugin.** With no external plugins installed, built-in fallbacks still do the whole job. An enabled plugin adds or replaces its part only when chosen to do so. If it fails, the system falls back to the built-in path and leaves a trace of what happened. Languages, model sources, tools, interfaces, and commercial add-ons can all grow as plugins.
- **Openness is how we work, not a pose we strike.** The default web UI is only one possible face. Stable SDKs and event streams let Vue, Vben, other frameworks, and your own systems plug in. We are just as willing to call on external strengths such as Claude Code, Qoder, or Doubao’s working modes. Not everything has to be rebuilt from scratch. Getting the work done together matters more.

## All who come are guests

You do not have to agree with us first.

Take one scheduling idea, one shadow process, or one sentence that helps you get through the day. Use it commercially. Fork it. Bury it inside your own system. Read it once and walk away without a word. You may dislike the project as a whole and still find a small piece of it useful. If it helps you at all, it has already done part of its work.

Whoever you are, whatever language you speak, wherever you live, whatever machine you have, whether you are writing your first program or have spent half a lifetime in code — there is a chair for you here. AetherEvolve is not here to replace anyone, and it is not competing for a crown. The sea is vast because it turns no river away.

If you also believe that a system can learn to make itself better, come back often. Leave a star, bring an idea, fix a mistake, or simply stop by to see what it has grown today. Every kind of visit is a good one.

## An honest note

This project has been honest about its odds from the start: it will update slowly, and one day it may stop. Its founder has only two hands, and tokens cost money. It may grow into something formidable. It may also come to rest halfway up the mountain.

Even then, every step already taken still counts. Every step can be somebody else’s starting point.

The source code, tests, and usage documentation are released under the [Apache License 2.0](LICENSE): use them, change them, build a business on them, pass them on. Attribution is recorded in [NOTICE](NOTICE), and third-party components in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). The project name and marks are not part of that grant. The design notes, theory, and course materials live elsewhere; you can attend a talk or commission a piece of work, and that is one of the ways this long walk keeps paying for its next mile.

If any of this has made you a little curious, or if you would just like to see where it goes next, leave a star. It will not make the code smarter overnight. It will tell the next passer-by that someone is still here, working on a hard thing worth doing.

## With thanks

A list that will keep growing:

To **Strata** and **Basalt**, for bringing Qwen4-35B-A3B and Qwen3.8-Flash up on local hardware. To **DeepSeek**, for open-sourcing DSH. To every Chinese open-source model, and to the engineers behind them who leave weights, papers, code, and patience behind for those who come next.

And to everyone who writes down the road they walked. We are still on our way. When we get a little farther, we will come back and add more names.

---

**AetherEvolve**  
It began in a machine room. It hopes to become a field of lights that can find and answer one another.
