const { api, amount, config, contactShop } = require('../../lib/api');

Page({
  data: { loading: true, error: '', product: null, options: [], selected: null, quantity: 1, limit: 0 },
  onShow() { this.load(); },

  async load() {
    try {
      const data = await api('/product');
      const options = data.options.map(option => ({ ...option, displayPrice: amount(option.price) }));
      const selected = options.find(option => this.data.selected && option.id === this.data.selected.id) || options[0];
      const limit = selected ? Math.floor(2147483647 / selected.price) : 0;
      this.setData({
        product: data.product, imageUrl: data.imageUrl ? config.baseUrl + data.imageUrl : '',
        options, selected: selected || null, limit, quantity: Math.max(1, Math.min(limit, this.data.quantity)), error: ''
      });
    } catch (error) {
      this.setData({ error: error.message });
    } finally {
      this.setData({ loading: false });
    }
  },

  selectWeight(event) {
    const selected = this.data.options.find(option => option.id === Number(event.currentTarget.dataset.id));
    if (!selected) return;
    const limit = Math.floor(2147483647 / selected.price);
    this.setData({ selected, limit, quantity: Math.min(this.data.quantity, limit) });
  },

  changeQuantity(event) {
    const quantity = this.data.quantity + Number(event.currentTarget.dataset.step);
    if (quantity >= 1 && quantity <= this.data.limit) this.setData({ quantity });
  },

  buy() {
    if (!this.data.product.selling || !this.data.selected || this.data.error) return;
    wx.navigateTo({ url: '/pages/checkout/index?sku=' + this.data.selected.id + '&quantity=' + this.data.quantity });
  },

  orders() { wx.navigateTo({ url: '/pages/orders/index' }); },
  contact() { contactShop(this.data.product && this.data.product.contact); },

  onShareAppMessage() {
    const product = this.data.product;
    return { title: product ? product.name + ' · 橙心小蔡' : '橙心小蔡', path: '/pages/product/index' };
  }
});
