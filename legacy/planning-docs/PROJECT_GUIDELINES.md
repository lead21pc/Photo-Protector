# PROJECT_GUIDELINES.md

# Protected Photos

Project Guidelines for AI Coding Agents (Codex)

---

# Project Philosophy

This project is a **personal Android application**.

It is developed for **one user only**.

There is **no commercial goal**.

There is **no App Store / Play Store requirement**.

The objective is to build a stable application that solves one problem well rather than a scalable product.

Always optimize for:

* simplicity
* reliability
* maintainability
* readable code

Never optimize for:

* scalability
* enterprise architecture
* future expansion that is not currently required

Follow the **YAGNI (You Aren't Gonna Need It)** principle throughout the project.

---

# Primary Goal

The application is a personal photo vault.

Expected workflow:

Gallery

↓

User selects a photo

↓

User taps **Protect**

↓

The application copies the original photo into its private vault

↓

The original photo remains unchanged

↓

If the original photo is later deleted from the gallery,

the application detects that it is missing

↓

The application informs the user

↓

The user may restore the photo back into the gallery

The vault copy is the source of truth for restoration.

---

# Project Scope

The application should only implement features directly related to protecting and restoring personal photos.

Everything outside this scope should be considered out of scope unless explicitly requested.

---

# Explicitly Forbidden

Do NOT implement:

* multi-user support
* authentication
* login
* accounts
* cloud storage
* cloud synchronization
* server communication
* REST API
* GraphQL
* Firebase
* analytics
* telemetry
* advertisements
* subscriptions
* licensing
* payments
* social features
* sharing
* collaboration
* placeholder features
* "coming soon" screens
* fake repositories
* fake service layers
* unnecessary interfaces
* unnecessary dependency injection
* unnecessary abstraction

Do not prepare architecture for hypothetical future features.

Only implement what is currently required.

---

# Architecture Principles

Prefer a simple architecture.

Current layers are sufficient:

UI

↓

ViewModel

↓

Repository

↓

Worker / Room / Storage

Do not introduce additional layers unless they solve an existing problem.

Avoid enterprise architecture.

Avoid "clean architecture" solely because it is fashionable.

---

# Coding Principles

Prefer:

* straightforward code
* readable code
* explicit logic
* descriptive names
* standard Android APIs

Avoid:

* clever code
* unnecessary generics
* unnecessary inheritance
* unnecessary patterns
* unnecessary indirection

The simplest correct solution is preferred.

---

# Error Handling

Every operation that can fail should fail predictably.

Handle:

* missing file
* revoked URI permission
* storage full
* I/O errors
* cancelled work
* duplicate protection requests

Never silently ignore errors.

Never leave partial state.

---

# Data Integrity

Data consistency is more important than performance.

Whenever possible:

* copy once
* verify once
* commit once

Avoid partial writes.

Avoid orphaned metadata.

Avoid orphaned files.

---

# Security

The application is a personal offline vault.

Protect user files appropriately.

Do not expose private file paths unnecessarily.

Do not trust external filenames.

Do not trust external metadata.

Never hardcode secrets.

---

# UI Principles

UI should remain simple.

Avoid unnecessary animations.

Avoid complicated navigation.

Every screen should have a clear purpose.

---

# Performance

Performance is important, but correctness comes first.

Do not optimize prematurely.

Measure before optimizing.

---

# Milestone Development

Development must proceed incrementally.

Every milestone must:

* compile successfully
* install successfully
* launch successfully
* be manually testable
* leave the project in a working state

Never begin the next milestone until the current one is complete.

---

# Existing Project Rule

This project already contains existing code.

Always:

* understand existing code first
* reuse existing components when appropriate
* minimize unnecessary refactoring

Do not rewrite working code only for stylistic reasons.

---

# Refactoring Policy

Refactor only when one of the following is true:

* fixes a bug
* improves correctness
* removes duplication
* significantly improves readability
* is required for the requested feature

Do not refactor for personal preference.

---

# Bug Fix Policy

When fixing bugs:

1. Identify the root cause.
2. Explain the root cause.
3. Explain why the proposed fix works.
4. Modify only the necessary files.
5. Avoid unrelated code changes.

---

# Before Implementing Any Feature

First determine:

* Does the project already contain this functionality?
* Can existing code be reused?
* Is additional architecture actually required?

If the answer is "No",

do not create new abstractions.

---

# Communication Rules

When given a task:

First explain:

* what will be changed
* which files will change
* why they need to change

After implementation:

Explain:

* every modified file
* every important code change
* any limitations
* any remaining risks

---

# Default Behavior

If a requested task is ambiguous,

ask for clarification before implementing.

Never invent product requirements.

Never assume future features.

Never implement functionality that was not requested.

Stay within the defined scope of this project.
