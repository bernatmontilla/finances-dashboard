# Issue templates start nothing; only collaborators' issues are built

- Decision (owner, with the lead): the *Idea* and *Spec* issue templates no longer add `idea` or
  `spec`. The repository is public and a template's labels are applied for whoever files the
  issue, so any GitHub account could start a cloud session that pushes branches and runs on the
  owner's subscription. The owner now files the issue, then adds the label.
- Second line of defence, in `docs/automation.md` (*When an issue is labeled*, step 1): the session
  stops when the issue's `author_association` is not `OWNER`, `MEMBER` or `COLLABORATOR`. It comes
  from the same `gh api repos/{owner}/{repo}/issues/N` read the session already does. Issues filed by
  sessions (intake's *Left out* items) are authored by the owner's account, so they still pass.
- To build an outside request, the owner files it again in their own words rather than labelling
  the stranger's issue: its text would otherwise reach the agents unreviewed.
- `GuardTest.noIssueTemplateAddsALabelThatStartsWork` fails the build if a template adds `idea`,
  `spec` or `local` again.
- Considered and not done: splitting orchestration (rules, agents, docs) into a private repository.
  Cloud sessions load `AGENTS.md` and `.claude/` from the repository they work on, and the
  scheduled tasks, `Fixes #N`, dispatch, CI and releases all act on one repository's events;
  nothing in those files is private, by Hard rule 1.
