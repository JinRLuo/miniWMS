Component({
  properties: { warehouse: { type: Object, value: null }, warehouses: { type: Array, value: [] }, compact: { type: Boolean, value: false } },
  data: { index: 0, error: '' },
  observers: {
    'warehouse, warehouses'(warehouse, warehouses) {
      this.setData({ index: Math.max(0, (warehouses || []).findIndex(item => warehouse && item.id === warehouse.id)) })
    },
  },
  methods: {
    change(event) {
      const warehouse = this.data.warehouses[Number(event.detail.value)]
      if (!warehouse) return
      try { getApp().switchWarehouse(warehouse.id); this.setData({ error: '' }) }
      catch (error) { this.setData({ error: error.message }) }
    },
  },
})
