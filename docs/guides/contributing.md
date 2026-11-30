# Contributing

1. Create a branch from `main` (`feature/...` or `fix/...`).
2. Keep commits focused and use [Conventional Commits](https://www.conventionalcommits.org/) (`feat:`, `fix:`,
   `build:`, `docs:`, `test:`).
3. Run `./mvnw verify` before opening a pull request. GitHub Actions runs the same build on every pull request.
4. If you change retrieval (embedding model, prompt, threshold, documents), run `EVAL_ANSWERS=true eval/run-eval.sh`
   and include the relevant numbers from `eval/reports/latest.md` in the pull request.
5. Changes to an event record in `common` are contract changes: keep them backward compatible or version the topic
   (`*.v2`).
6. Update the [changelog](../CHANGELOG.md).
