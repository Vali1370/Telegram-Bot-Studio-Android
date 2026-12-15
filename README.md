# Telegram Bot Studio

A bilingual Persian/English Android app for visually designing and managing Telegram bots.

## Current foundation
- Native Android app using Kotlin and Jetpack Compose
- Persian / English interface switch
- Dashboard, bot list, visual-flow preview and settings
- Starter GitHub Actions workflow for debug APK builds

## Planned milestones
1. Persistent bot projects and secure token storage
2. Telegram Bot API integration
3. Editable drag-and-drop visual flow editor
4. Local foreground execution and remote server deployment
5. User management, broadcast, analytics and reusable templates

## Security
Never commit Telegram bot tokens. Tokens must be stored securely on-device and on the server in production. Server-side validation is required for all bot configuration and actions.

## Build
Requires JDK 17 and Gradle 8.9:
`gradle assembleDebug`
