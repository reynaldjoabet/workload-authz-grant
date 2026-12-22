package wag

import io.github.iltotore.iron.*

import wag.model.Scope

/** Example scopes. The draft defines none, and [[wag.model.Scope]] accepts any valid OAuth scope.
  *
  * `SupportDesk`, `Delivery` and `Fintech` are made up for this library, in the `resource:action` style. The others are
  * names that real providers publish, in each provider's own style, except `Stripe`, which is rewritten with dots.
  *
  * Rules the made-up ones follow:
  *
  *   - One scope per risky action, so that one Agent need not hold both halves of it.
  *   - No wildcards, ids, customer names or roles in a scope.
  *   - Scopes are compared exactly: `tickets:write` does not include `tickets:read`.
  */
object ScopeExamples {

  /** A support desk API. */
  object SupportDesk {

    /** List and view tickets. */
    val TicketsRead: Scope = Scope("tickets:read")

    /** Create and update tickets. */
    val TicketsWrite: Scope = Scope("tickets:write")

    /** Delete tickets. */
    val TicketsDelete: Scope = Scope("tickets:delete")

    /** Add and edit comments. */
    val CommentsWrite: Scope = Scope("comments:write")

    /** Download attachments. */
    val AttachmentsRead: Scope = Scope("attachments:read")
  }

  /** Builds and deployments. */
  object Delivery {

    /** View builds and logs. */
    val BuildsRead: Scope = Scope("builds:read")

    /** Start a build. */
    val BuildsRun: Scope = Scope("builds:run")

    /** Deploy to staging. */
    val DeploymentsStagingCreate: Scope = Scope("deployments.staging:create")

    /** Deploy to production. */
    val DeploymentsProductionCreate: Scope = Scope("deployments.production:create")

    /** Read secret values. */
    val SecretsRead: Scope = Scope("secrets:read")
  }

  /** Accounts, payments, cards and risk. A scope says what an Agent may do, not how much or to whom: the API still has
    * to check amounts, daily totals, payees and human approval.
    */
  object Fintech {

    // Accounts and customers

    /** View accounts, with masked numbers. */
    val AccountsRead: Scope = Scope("accounts:read")

    /** View full account numbers and IBANs. */
    val AccountsDetailsRead: Scope = Scope("accounts.details:read")

    /** View balances. */
    val BalancesRead: Scope = Scope("balances:read")

    /** View transactions. */
    val TransactionsRead: Scope = Scope("transactions:read")

    /** View basic customer details. */
    val CustomersRead: Scope = Scope("customers:read")

    /** View identity documents. */
    val KycDocumentsRead: Scope = Scope("kyc.documents:read")

    // Moving money

    /** View payments and their status. */
    val PaymentsRead: Scope = Scope("payments:read")

    /** Prepare a payment. */
    val PaymentsCreate: Scope = Scope("payments:create")

    /** Approve a payment, so the money moves. */
    val PaymentsApprove: Scope = Scope("payments:approve")

    /** Cancel a pending payment. */
    val PaymentsCancel: Scope = Scope("payments:cancel")

    /** Add a new payee. */
    val BeneficiariesCreate: Scope = Scope("beneficiaries:create")

    /** Issue a refund. */
    val RefundsCreate: Scope = Scope("refunds:create")

    // Cards and risk

    /** Block a card. */
    val CardsFreeze: Scope = Scope("cards:freeze")

    /** Unblock a card. */
    val CardsUnfreeze: Scope = Scope("cards:unfreeze")

    /** Change spending limits. */
    val CardsLimitsUpdate: Scope = Scope("cards.limits:update")

    /** View fraud alerts. */
    val FraudAlertsRead: Scope = Scope("fraud.alerts:read")

    /** Close a fraud case. */
    val FraudCasesResolve: Scope = Scope("fraud.cases:resolve")

    /** View ledger entries. */
    val LedgerRead: Scope = Scope("ledger:read")

    // What each kind of Agent would get

    /** Compares transactions with the ledger. Nothing here moves money. */
    val ReconciliationAgent: Set[Scope] = Set(TransactionsRead, LedgerRead)

    /** Prepares payments. It can neither approve them nor add a payee. */
    val InvoicePayerAgent: Set[Scope] = Set(PaymentsRead, PaymentsCreate)

    /** Can freeze a card. Unfreezing is left to a person. */
    val FraudMonitorAgent: Set[Scope] = Set(TransactionsRead, FraudAlertsRead, CardsFreeze)

    /** Sees accounts with masked numbers only. */
    val SupportAgent: Set[Scope] = Set(AccountsRead, TransactionsRead)
  }

  // Names that real providers publish, taken from their documentation in December 2026. `Adyen` and `Coinbase` have every
  // scope on their pages; `Stripe` is a selection. Check the provider's page before using one.

  /** The UK Open Banking standard. HSBC, Barclays and NatWest list these three in their OAuth metadata. They are broad
    * on purpose: the finer detail is in the customer's consent.
    *
    * @see
    *   https://openbankinguk.github.io/read-write-api-site3/v4.0/profiles/read-write-data-api-profile.html
    */
  object UkOpenBanking {

    /** Read account information. */
    val Accounts: Scope = Scope("accounts")

    /** Start payments. */
    val Payments: Scope = Scope("payments")

    /** Confirm that funds are available. */
    val FundsConfirmations: Scope = Scope("fundsconfirmations")
  }

  /** Based on Stripe Apps permissions, written here as `resource.action`. Stripe itself uses an underscore
    * (`balance_read`), so these are not the names to send to Stripe.
    */
  object Stripe {

    /** View the current and pending balance. */
    val BalanceRead: Scope = Scope("balance.read")

    /** List and view charges and refunds. */
    val ChargeRead: Scope = Scope("charge.read")

    /** Create and capture charges, and issue refunds. */
    val ChargeWrite: Scope = Scope("charge.write")

    /** List and view Payment Intents. */
    val PaymentIntentRead: Scope = Scope("payment_intent.read")

    /** Create, confirm, capture and cancel Payment Intents. */
    val PaymentIntentWrite: Scope = Scope("payment_intent.write")

    /** List and view payouts. */
    val PayoutRead: Scope = Scope("payout.read")

    /** Send money from the Stripe balance to a bank account. */
    val PayoutWrite: Scope = Scope("payout.write")

    /** Move money to a connected account. */
    val TransferWrite: Scope = Scope("transfer.write")

    /** List and view customers. */
    val CustomerRead: Scope = Scope("customer.read")

    /** Update and close disputes, and submit evidence. */
    val DisputeWrite: Scope = Scope("dispute.write")

    /** Create, update and deactivate issued cards. */
    val IssuingCardWrite: Scope = Scope("issuing_card.write")
  }

  /** Adyen, `resource:action` with dots inside the resource. Raw card data has its own scope, off by default.
    *
    * @see
    *   https://docs.adyen.com/partners/oauth/scopes
    */
  object Adyen {

    /** View webhook settings. */
    val WebhookRead: Scope = Scope("psp.webhook:read")

    /** View, create, edit and delete webhook settings. */
    val WebhookWrite: Scope = Scope("psp.webhook:write")

    /** Process online payments. */
    val OnlinePaymentWrite: Scope = Scope("psp.onlinepayment:write")

    /** Store payment details for recurring payments. Extends `psp.onlinepayment:write`. */
    val OnlinePaymentTokenizationWrite: Scope = Scope("psp.onlinepayment.tokenization:write")

    /** Submit raw card data. Extends `psp.onlinepayment:write`. */
    val RawCardDataWrite: Scope = Scope("psp.rawcarddata:write")

    /** Create and update payment links. Adyen writes this one with a colon after `psp`. */
    val PayByLinkWrite: Scope = Scope("psp:paybylink:write")

    /** Change merchant account settings. */
    val AccountSettingsWrite: Scope = Scope("psp.accountsettings:write")

    /** Send requests to payment terminals through the Cloud device API. */
    val CloudDeviceApiWrite: Scope = Scope("psp.clouddeviceapi:write")
  }

  /** Coinbase, `product:resource:action`. Sending money out is separate from moving it between the user's own accounts.
    *
    * @see
    *   https://docs.cdp.coinbase.com/coinbase-app/oauth2-integration/scopes
    */
  object Coinbase {

    /** List accounts and their balances. */
    val AccountsRead: Scope = Scope("wallet:accounts:read")

    /** Create an account, such as a BTC wallet. */
    val AccountsCreate: Scope = Scope("wallet:accounts:create")

    /** Update an account, such as its name. */
    val AccountsUpdate: Scope = Scope("wallet:accounts:update")

    /** Delete an account. */
    val AccountsDelete: Scope = Scope("wallet:accounts:delete")

    /** List stablecoin accounts and their balances. `wallet:accounts:read` takes precedence over it. */
    val StablecoinsBalanceRead: Scope = Scope("coinbase:stablecoins:balance-read")

    /** List an account's bitcoin or ethereum addresses. */
    val AddressesRead: Scope = Scope("wallet:addresses:read")

    /** Create bitcoin or ethereum addresses. */
    val AddressesCreate: Scope = Scope("wallet:addresses:create")

    /** List an account's buys. */
    val BuysRead: Scope = Scope("wallet:buys:read")

    /** Buy bitcoin or ethereum. */
    val BuysCreate: Scope = Scope("wallet:buys:create")

    /** List an account's sells. */
    val SellsRead: Scope = Scope("wallet:sells:read")

    /** Sell bitcoin or ethereum. */
    val SellsCreate: Scope = Scope("wallet:sells:create")

    /** List trades. */
    val TradesRead: Scope = Scope("wallet:trades:read")

    /** Create trades. */
    val TradesCreate: Scope = Scope("wallet:trades:create")

    /** List an account's deposits. */
    val DepositsRead: Scope = Scope("wallet:deposits:read")

    /** Create a deposit. */
    val DepositsCreate: Scope = Scope("wallet:deposits:create")

    /** List an account's withdrawals. */
    val WithdrawalsRead: Scope = Scope("wallet:withdrawals:read")

    /** Create a withdrawal. */
    val WithdrawalsCreate: Scope = Scope("wallet:withdrawals:create")

    /** List an account's transactions. */
    val TransactionsRead: Scope = Scope("wallet:transactions:read")

    /** Send bitcoin or ethereum. */
    val TransactionsSend: Scope = Scope("wallet:transactions:send")

    /** Request bitcoin or ethereum from another user. */
    val TransactionsRequest: Scope = Scope("wallet:transactions:request")

    /** Move funds between the user's own accounts. */
    val TransactionsTransfer: Scope = Scope("wallet:transactions:transfer")

    /** List payment methods, such as bank accounts. */
    val PaymentMethodsRead: Scope = Scope("wallet:payment-methods:read")

    /** Remove a payment method. */
    val PaymentMethodsDelete: Scope = Scope("wallet:payment-methods:delete")

    /** View the limits of payment methods. Used together with `wallet:payment-methods:read`. */
    val PaymentMethodsLimits: Scope = Scope("wallet:payment-methods:limits")

    /** View detailed user information. */
    val UserRead: Scope = Scope("wallet:user:read")

    /** Update the user. */
    val UserUpdate: Scope = Scope("wallet:user:update")

    /** View the user's email address. */
    val UserEmail: Scope = Scope("wallet:user:email")

    /** List the user's notifications. */
    val NotificationsRead: Scope = Scope("wallet:notifications:read")

    /** View the user's Coinbase One subscription. */
    val SubscriptionRead: Scope = Scope("wallet:subscription:read")

    /** View the user's watchlist. Does not include updating it. */
    val WatchlistRead: Scope = Scope("wallet:watchlist:read")

    /** Add, remove or reorder watchlist items. Does not include reading it. */
    val WatchlistUpdate: Scope = Scope("wallet:watchlist:update")

    /** Get a refresh token. */
    val OfflineAccess: Scope = Scope("offline_access")
  }
}
