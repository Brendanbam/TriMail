package com.trimail.data.local

import com.trimail.domain.classify.PackageBillExtractor
import com.trimail.domain.model.AccountType
import com.trimail.domain.model.Attachment
import com.trimail.domain.model.Category
import com.trimail.domain.model.EmailMessage
import com.trimail.domain.model.Folder
import com.trimail.domain.model.MailAccount
import com.trimail.domain.model.RuleAction
import com.trimail.domain.model.RuleMatch
import com.trimail.domain.model.SenderRule

fun MessageEntity.toDomain() = EmailMessage(
    key = msgKey,
    accountId = accountId,
    threadKey = threadKey,
    folder = runCatching { Folder.valueOf(folder) }.getOrDefault(Folder.INBOX),
    fromName = fromName,
    fromEmail = fromEmail,
    to = toList.split(',').map { it.trim() }.filter { it.isNotEmpty() },
    cc = ccList.split(',').map { it.trim() }.filter { it.isNotEmpty() },
    subject = subject,
    snippet = snippet,
    bodyText = bodyText,
    bodyHtml = bodyHtml,
    dateMillis = dateMillis,
    isRead = isRead,
    isStarred = isStarred,
    isOutgoing = isOutgoing,
    hasAttachments = hasAttachments,
    category = runCatching { Category.valueOf(category) }.getOrDefault(Category.PRIMARY),
    needsReply = needsReply,
    listUnsubscribe = listUnsubscribe,
    listUnsubscribePost = listUnsubscribePost,
    messageIdHeader = messageIdHeader,
    references = referencesHeader,
    snoozedUntil = snoozedUntil,
    pinned = pinned,
    muted = muted,
    labels = labels.split(',').map { it.trim() }.filter { it.isNotEmpty() },
    tracking = PackageBillExtractor.decodeTracking(tracking),
    billDueDate = billDueDate,
    billAmount = billAmount,
    calendar = calendar,
    replyTo = replyTo,
    followUpDismissed = followUpDismissed,
    important = important,
    bulkMail = isBulk,
)

fun AccountEntity.toDomain() = MailAccount(
    id = id,
    type = AccountType.valueOf(type),
    email = email,
    displayName = displayName,
    label = label,
    colorIndex = colorIndex,
    needsReauth = needsReauth,
    lastSyncMillis = lastSyncMillis,
    lastError = lastError,
)

fun AttachmentEntity.toDomain() = Attachment(id, messageKey, filename, mimeType, size, localPath)

fun RuleEntity.toDomain() = SenderRule(
    id = id,
    match = RuleMatch.valueOf(match),
    pattern = pattern,
    action = RuleAction.valueOf(action),
    label = label,
    enabled = enabled,
)

fun SenderRule.toEntity() = RuleEntity(id, match.name, pattern.trim(), action.name, label, enabled)
