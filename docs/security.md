# Security

## Roles and permissions

| Role | Permissions |
|---|---|
| Customer | `orders:place`, for their own cart and orders |
| Inventory manager | `catalog:manage`, `stock:read`, `stock:manage` |
| Order manager | `orders:manage`, `stock:read`, `reports:read` |
| Warehouse manager | `stock:read`, `shipments:manage` |
| Payment admin | `payments:manage`, `reports:read` |
| System admin | `users:manage`, `audit:read`, `events:manage` |

Anyone can browse products and categories. Every endpoint declares its rule
with `@PreAuthorize`, and a test fails if one does not.

## Tokens

Only the identity service has the private key that signs access tokens (RS256). Other services check them with the public
key from `/.well-known/jwks.json`, and cannot create any. Services have their own tokens, with
[only the permissions they need](services.md).

| Token | Lifetime | Purpose |
|---|---|---|
| Access token | 10 minutes | Sent with every request |
| Refresh token | One use, for up to 30 days after login | Gets new tokens |

If a refresh token is used twice, the login ends, because the token was
probably stolen.

## Passwords

- Changing a password needs the current one. Resetting it needs a code from an
  email, which works once, for 30 minutes.
- Both end every login of the user and send a warning email.
- Emails about orders are stored in the notification service, without the address. Order managers can see that an email was
  sent, but not to which address.
- Asking for a code gives the same answer whether or not the account exists.

## Protection against attacks

| Protection | Limit | If it fails |
|---|---|---|
| Requests per IP address | 300 per minute, 20 for `/auth` | Requests are allowed while Redis is down |
| Password checks per account | 10 in 15 minutes | Nobody can sign in while PostgreSQL is down |

A correct password or a password reset clears the count of password checks.

## Payments

- We receive a token instead of card details, and reject everything that does not
  look like a token.
- The token is deleted as soon as the payment has a result. The database checks
  this.
- Payment admins see payments and refund them, but never see a token.

## Proxies

With a proxy in front of the gateway, all requests seem to come from one address. Then set
`FORWARD_HEADERS=native`, and `TRUSTED_PROXIES` to a regular expression with the addresses of the proxies. The
gateway believes the header `X-Forwarded-For` only from them. Without this, it ignores the header.

The proxy itself must see the real address too. In a cloud, this often needs
`externalTrafficPolicy: Local` or the PROXY protocol.

## Containers

- A service does not run as root, cannot get more rights, and cannot change its own files.
- CI looks for known security problems in every image, and builds all images again every Monday.
- Each image lists what is in it and how it was built, for example to find out later whether a library with
  a new problem is in use: `docker buildx imagetools inspect <image> --format '{{ json .SBOM }}'`

## Backups

A [backup](backup.md) contains everything: addresses, password hashes and all tokens. So whoever can read it
needs the same trust as for the databases. In production, store it encrypted. The program that makes it has
its own user, which can copy the files of PostgreSQL, but cannot change anything.

After a restore, everybody has to sign in again. A logout that happened after that moment is forgotten, and a
stolen login would work again.

## Audit log

Every change to users, products, categories, promotions, warehouses, stock and shipments
is saved with the user who made it, in the same transaction. So are refunds, orders
that a manager cancels or retries, emails that are sent again, repairs of events, logins, blocked logins and suspected token theft. System
admins read it with `GET /api/v1/audit-entries` for the core, and `GET /api/v1/services/<name>/audit-entries` for
the other services. A database trigger rejects edits and deletes.

## Known limits

- After a role change, deactivation or password change, an existing access token
  still works for up to 10 minutes.
- Registration reveals whether an email already has an account.
- Two browser tabs that refresh at the same moment end the login.
- Someone can block another person's login by guessing on purpose. The owner can
  still get in with a password reset.
- The gateway counts requests, but the services do not. In Kubernetes, a network policy makes sure that
  only the gateway can be reached from outside.
- The audit log grows forever. Old entries are not archived yet.
- Grafana has no login, because only your own computer can reach it. In production, it needs one
  (Phase 15).
