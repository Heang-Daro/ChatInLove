# In Love Code Bridge CLI

Connects a local project folder on your computer to **In Love Assistance** so the bot can read and edit files in that folder with your permission.

## Usage

```bash
cd /path/to/your/project
node /path/to/chat-love-in/tools/inlove-bridge/index.js --api https://chartinlovebackend.onrender.com
```

1. The CLI prints a 6-digit **Pairing Code**.
2. Send `/pair <6-digit-code>` to **In Love Assistance** in ChatInLove (or enter it in Settings).
3. Keep the terminal open while chatting. By default, every `write_file` and `apply_patch` asks `[y/N]` confirmation in your terminal (pass `--auto-approve` to skip prompts).
