module.exports = ({ config }) => {
  const blockedPermissions = [
    'android.permission.SYSTEM_ALERT_WINDOW',
    'android.permission.READ_EXTERNAL_STORAGE',
    'android.permission.WRITE_EXTERNAL_STORAGE',
    ...(config.android?.blockedPermissions ?? []),
  ];

  return {
    ...config,
    android: {
      ...config.android,
      blockedPermissions,
    },
  };
};
