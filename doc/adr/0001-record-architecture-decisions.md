# 1. Record architecture decisions

Date: 2026-12-01

## Status

Accepted

## Context

This project is a FOSS Wear OS calendar that several agents (Claude Code, Codex) and the owner will work on over time. Choices like where calendar data comes from and how Google sign-in works are expensive to undo, and the reasoning behind them is easy to lose between sessions.

## Decision

We will record architecturally significant decisions as Architecture Decision Records in `doc/adr/`, in the format described by Michael Nygard in "Documenting Architecture Decisions" (2011). One decision per record, numbered in order, never edited after acceptance except to mark it superseded.

## Consequences

Future readers can find why the app is shaped the way it is without asking. Each costly choice costs a short write-up. Records that are superseded stay in place as history, so the index must be regenerated whenever one is added.
