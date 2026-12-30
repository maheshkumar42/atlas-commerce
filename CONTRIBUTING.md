# Development Standards

- **Formatting:** run `./mvnw spotless:apply` before committing.
- **Modules:** put public types in the module's root package and everything else
  under `internal`. Add a dependency only if the context map allows it.
- **Services:** a service never uses the classes or the database of another one. Describe what
  they send to each other in `contracts`, and test it on both sides.
- **Database:** never edit a migration that has been pushed. Add a new one.
- **Errors:** return problem details. Never expose internal messages.
- **Logs:** never log passwords, tokens, payment data or personal data.
- **Tests:** cover the failure cases, not only the successful one.
- **Commits:** keep them small, with a message starting with a verb.

## Review checklist

- Does it protect the business rules in `docs/prd.md`?
- Is each transaction short and limited to one module?
- What happens if it runs twice, or stops halfway?
- Is access checked, and is input validated?
- Do the tests prove it, and is the documentation still true?