const linuxKeyrings = new Set(['gnome-libsecret', 'kwallet', 'kwallet5', 'kwallet6'])

/** Adapt the official DevKit in the operator's trusted Electron main process. */
export function operatorClient({ createChatGPT, safeStorage, storageDir, openExternal, platform }) {
  const secure = () => safeStorage.isEncryptionAvailable() &&
    (platform !== 'linux' || linuxKeyrings.has(safeStorage.getSelectedStorageBackend()))
  if (!secure()) throw new Error('Требуется защищённое хранилище системы.')
  return createChatGPT({
    appName: 'Iron Horizon Chepukha',
    appId: 'iron-horizon-chepukha',
    redirectPort: 0,
    sendHostId: true,
    storageDir,
    openBrowser(value) {
      const url = new URL(value)
      if (url.origin !== 'https://auth.openai.com' ||
          url.pathname !== '/api/accounts/authorize' ||
          url.username || url.password || url.hash) {
        throw new Error('Недопустимый адрес входа.')
      }
      return openExternal(url.href)
    },
    credentialEncryption: {
      id: 'iron-horizon-chepukha-electron-v1',
      isAvailable: secure,
      encrypt(value) {
        if (!secure()) throw new Error('Хранилище недоступно.')
        return safeStorage.encryptString(value)
      },
      decrypt(value) {
        if (!secure()) throw new Error('Хранилище недоступно.')
        return safeStorage.decryptString(Buffer.from(value))
      },
    },
  })
}
