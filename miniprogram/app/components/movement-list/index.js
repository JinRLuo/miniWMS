Component({
  properties: { rows: { type: Array, value: [] } },
  data: { expandedId: null },
  methods: {
    toggle(event) {
      const id = event.currentTarget.dataset.id
      this.setData({ expandedId: this.data.expandedId === id ? null : id })
    },
  },
})
