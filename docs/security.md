# Security

## Roles and permissions

| Role | Permissions |
|---|---|
| Customer | Own account only |
| Inventory manager | `catalog:manage`, `stock:read`, `stock:manage` |
| Order manager | `stock:read` |
| Warehouse manager | `stock:read` |
| Payment admin | None yet |
| System admin | `users:manage` |

Anyone can browse products and categories. Every endpoint declares its rule
with `@PreAuthorize`, and a test fails if one does not.

## Tokens

| Token | Lifetime | Purpose |
|---|---|---|
| Access token | 10 minutes | Sent with every request |
| Refresh token | One use, for up to 30 days after login | Gets new tokens |

If a refresh token is used twice, the login ends, because the token was
probably stolen.

## Known limits

- After a role change or deactivation, an existing access token still works
  for up to 10 minutes.
- Registration reveals whether an email already has an account.
- Two browser tabs that refresh at the same moment end the login.