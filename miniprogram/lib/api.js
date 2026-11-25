const config = require('./config');
const tokenKey = 'orange-shop-session:' + config.baseUrl;
let signingIn;

function request(path, method, data, token) {
  return new Promise((resolve, reject) => {
    wx.request({
      url: config.baseUrl + '/api' + path,
      method,
      data,
      timeout: 18000,
      header: token ? { Authorization: 'Bearer ' + token } : {},
      success(response) {
        if (response.statusCode >= 200 && response.statusCode < 300) {
          resolve(response.data);
        } else {
          const error = new Error(response.data && response.data.message || '操作暂未完成，请稍后重试');
          error.status = response.statusCode;
          reject(error);
        }
      },
      fail() { reject(new Error('无法连接小店，请检查网络后重试')); }
    });
  });
}

function wechatCode() {
  return new Promise((resolve, reject) => {
    wx.login({
      success(result) { result.code ? resolve(result.code) : reject(new Error('微信登录失败')); },
      fail() { reject(new Error('微信登录失败')); }
    });
  });
}

function requestKey() {
  // An idempotency key only. It never grants access to an order.
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, part => {
    const digit = Math.floor(Math.random() * 16);
    return (part === 'x' ? digit : (digit & 3) | 8).toString(16);
  });
}

function session() {
  const existing = wx.getStorageSync(tokenKey);
  if (existing) return Promise.resolve(existing);
  if (signingIn) return signingIn;
  signingIn = (async () => {
    try {
      let code;
      if (config.demo) {
        const key = 'orange-shop-demo-buyer';
        code = wx.getStorageSync(key);
        if (!code) {
          code = 'demo-' + requestKey();
          wx.setStorageSync(key, code);
        }
      } else {
        code = await wechatCode();
      }
      const data = await request('/session', 'POST', { code });
      wx.setStorageSync(tokenKey, data.token);
      return data.token;
    } finally {
      signingIn = undefined;
    }
  })();
  return signingIn;
}

async function api(path, method = 'GET', data, authenticated = false) {
  if (!authenticated) return request(path, method, data);
  const token = await session();
  try {
    return await request(path, method, data, token);
  } catch (error) {
    if (error.status !== 401) throw error;
    if (wx.getStorageSync(tokenKey) === token) wx.removeStorageSync(tokenKey);
    return request(path, method, data, await session());
  }
}

function amount(cents) {
  return (cents / 100).toFixed(2);
}

function localTime(iso) {
  if (!iso) return '';
  const time = new Date(iso);
  return [time.getFullYear(), String(time.getMonth() + 1).padStart(2, '0'),
    String(time.getDate()).padStart(2, '0')].join('-') + ' ' +
    [String(time.getHours()).padStart(2, '0'), String(time.getMinutes()).padStart(2, '0')].join(':');
}

function showError(error) {
  wx.showToast({ title: error.message || '请稍后重试', icon: 'none', duration: 2800 });
}

function contactShop(contact) {
  wx.showModal({
    title: '联系店家',
    content: contact || '店铺暂未配置客服联系方式。',
    showCancel: Boolean(contact),
    cancelText: '关闭',
    confirmText: contact ? '复制' : '知道了',
    success(result) {
      if (result.confirm && contact) wx.setClipboardData({ data: contact });
    }
  });
}

module.exports = { api, amount, localTime, config, showError, contactShop, requestKey };
