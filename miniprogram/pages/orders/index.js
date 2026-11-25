const { api, amount, localTime } = require('../../lib/api');

Page({
  data: { orders: [], loading: false, error: '', more: false, page: 0 },
  onShow() { this.load(true); },
  onPullDownRefresh() { this.load(true).finally(() => wx.stopPullDownRefresh()); },
  onReachBottom() { if (this.data.more) this.load(false); },
  retry() { this.load(true); },

  async load(reset) {
    const generation = reset ? (this.generation || 0) + 1 : this.generation;
    if (!reset && this.data.loading) return;
    this.generation = generation;
    const page = reset ? 0 : this.data.page + 1;
    this.setData({ loading: true, error: '' });
    try {
      const result = await api('/orders?page=' + page, 'GET', undefined, true);
      const additions = result.orders.map(order => ({
        ...order, money: amount(order.paidAmount == null ? order.total : order.paidAmount),
        time: localTime(order.createdAt)
      }));
      if (this.generation === generation) {
        const ids = new Set(this.data.orders.map(order => order.id));
        this.setData({ orders: reset ? additions : this.data.orders.concat(additions.filter(order => !ids.has(order.id))),
          page, more: result.more });
      }
    } catch (error) {
      if (this.generation === generation) this.setData({ error: error.message });
    } finally {
      if (this.generation === generation) this.setData({ loading: false });
    }
  },

  home() { wx.reLaunch({ url: '/pages/product/index' }); }
});
