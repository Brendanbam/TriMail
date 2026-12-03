# Expanded Auto-Clean

User approved the proposed categories and asked for main publication.
- Use cleanup-specific categories derived from cached sender/subject/snippet, tracking and existing bucket, rather than altering all inbox categorization or migrating Room.
- Preserve existing promo, receipt and bill controls. New automatic categories default off for existing configured installations; on new installations the global switch is still off and recommended retention defaults are shown. Personal/work and security are always protected; unknown automated Other is opt-in archive only.
- Separate promotions, newsletters, social notifications, receipts, delivered shipping, account notifications, verification codes, bills, personal/work, security, other. Unknown/in-transit shipments are protected. Only promotions may use Trash.
- Global and per-account retention with custom days; account overrides inherit unspecified defaults. Preview lists actual cached messages, their account and proposed move; revalidate before queueing and retry. No provider or database schema change.
- Regression tests: category protection, age, explicit delivery, account overrides, SQL inclusion of primary candidates, preview routing, persisted policy. Verify Python suite, debug CI, then integrate main and verify release workflow.
