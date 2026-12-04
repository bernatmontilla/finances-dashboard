# 346: the two goal marks

The `.goal-mark` chip of a savings goal (#302 gave both of its texts red) is split by what it says:

- **Under water** (`.goal-mark.under-water`): `--over`, red. The balance is below what is assigned to goals; red is for over and below zero.
- **Past its target date** (`.goal-mark.past-date`): `--attention`, amber. It needs the owner's attention; nothing is wrong with the money.

Both keep their warning sign and words (colour is never alone). `.goal-mark` keeps the shared chip shape and takes its border from
`currentColor`; the two modifiers set border and text colour from tokens, so no new hex value and dark mode comes from the token blocks.
`goalRow` in `fragments.html` is the only template that changed (the goals page, the goal form and the wealth page all use it).
The `.goal-mark` bullet in `302-colour-tokens.md` is replaced by this file. When a mark shows is unchanged.

Part (1) of the request (category colours in charts) was already built: every per-category chart uses `CategoryColour` / `.cat-N`
(#308, #312, #314, #417). The charts that do not are not per category.
