const { api, amount, localTime, contactShop, showError } = require('../../lib/api');

Page({
  data: { order: null, busy: false, error: '', contact: '' },

  async onLoad(params) {
    if (!/^[0-9a-f]{32}$/.test(params.id || '')) {
      this.setData({ error: '订单不存在' });
      return;
    }
    this.orderId = params.id;
    api('/product').then(data => this.setData({ contact: data.product.contact })).catch(() => {});
    await this.load();
    if (params.pay === '1' && this.data.order && this.data.order.canPay) await this.pay();
  },

  onPullDownRefresh() { this.refresh().finally(() => wx.stopPullDownRefresh()); },

  display(detail) {
    const { summary, refunds } = detail;
    const order = {
      ...detail,
      due: amount(summary.total),
      paid: summary.paidAmount == null ? '—' : '¥' + amount(summary.paidAmount),
      shipping: amount(detail.shippingFee), unit: amount(detail.unitPrice), refunded: amount(detail.refundedAmount),
      deadline: localTime(detail.expiresAt),
      refunds: refunds.map((item, index) => ({ ...item, key: String(index), money: amount(item.amount), time: localTime(item.createdAt) }))
    };
    this.setData({ order, error: '' });
  },

  async load() {
    if (!this.orderId) return;
    try {
      this.display(await api('/orders/' + this.orderId, 'GET', undefined, true));
    } catch (error) {
      this.setData({ error: error.message });
    }
  },

  async refresh() {
    if (!this.orderId) return;
    try {
      this.display(await api('/orders/' + this.orderId + '/refresh', 'POST', {}, true));
    } catch (error) {
      showError(error);
      await this.load();
    }
  },

  async pay() {
    if (!this.orderId || this.data.busy) return;
    this.setData({ busy: true });
    try {
      const path = '/orders/' + this.orderId;
      const result = await api(path + '/prepay', 'POST', {}, true);
      if (!result.payment) {
        await this.load();
        return;
      }
      if (result.payment.demo) {
        const proceed = await new Promise(resolve => wx.showModal({
          title: '本地模拟付款',
          content: '模拟支付 ¥' + this.data.order.due,
          confirmText: '模拟付款',
          success: reply => resolve(reply.confirm),
          fail: () => resolve(false)
        }));
        if (proceed) this.display(await api(path + '/demo-pay', 'POST', {}, true));
        return;
      }
      const { timeStamp, nonceStr, packageValue, signType, paySign } = result.payment;
      await new Promise(resolve => wx.requestPayment({
        timeStamp, nonceStr, package: packageValue, signType, paySign, complete: resolve
      }));
      await this.refresh();
    } catch (error) {
      showError(error);
    } finally {
      this.setData({ busy: false });
    }
  },

  contact() { contactShop(this.data.contact); },
  orders() { wx.redirectTo({ url: '/pages/orders/index' }); }
});
