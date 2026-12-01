import UIKit

/// The same photos, layout arithmetic and loader in a plain UICollectionView, only to compare: -big 1 -bench 1 -collection 1
final class CollectionGrid: UIView, UICollectionViewDataSource {
  private let g: GridLayout, thumbs: Thumbs, tier: Int
  let list: UICollectionView

  init(_ g: GridLayout, _ t: Thumbs, _ size: CGSize, scale: CGFloat) {
    self.g = g
    thumbs = t
    let px = g.cell * scale
    tier = px <= 130 ? 0 : px <= 400 ? 1 : 2
    list = UICollectionView(frame: CGRect(origin: .zero, size: size), collectionViewLayout: L(g))
    super.init(frame: CGRect(origin: .zero, size: size))
    backgroundColor = .systemBackground
    list.register(C.self, forCellWithReuseIdentifier: "c")
    list.dataSource = self
    list.contentInsetAdjustmentBehavior = .never
    addSubview(list)
    t.listen(self) { [weak self] uid in
      guard let self else { return }
      for c in list.visibleCells { if let c = c as? C, c.uid == uid { c.show(thumbs, tier) } }
    }
  }

  required init?(coder: NSCoder) { fatalError() }
  func end() {
    thumbs.listen(self, nil)
    removeFromSuperview()
  }

  func numberOfSections(in c: UICollectionView) -> Int { 1 }
  func collectionView(_ c: UICollectionView, numberOfItemsInSection s: Int) -> Int { g.lib.size }
  func collectionView(_ c: UICollectionView, cellForItemAt p: IndexPath) -> UICollectionViewCell {
    let x = c.dequeueReusableCell(withReuseIdentifier: "c", for: p) as! C
    x.uid = g.lib.uid(p.item)
    x.color = g.lib.color[p.item]
    x.image.image = nil
    x.contentView.backgroundColor = UIColor(rgb: x.color)
    x.show(thumbs, tier)
    thumbs.request(x.uid, tier)
    return x
  }

  final class C: UICollectionViewCell {
    let image = UIImageView()
    var uid = -1, color: RGB = 0
    override init(frame: CGRect) {
      super.init(frame: frame)
      image.contentMode = .scaleAspectFill
      image.clipsToBounds = true
      contentView.addSubview(image)
    }

    required init?(coder: NSCoder) { fatalError() }
    override func layoutSubviews() {
      super.layoutSubviews()
      image.frame = contentView.bounds
    }

    func show(_ t: Thumbs, _ tier: Int) { if let i = t.get(uid, tier) { image.image = UIImage(cgImage: i) } }
  }

  final class L: UICollectionViewLayout {
    let g: GridLayout
    init(_ g: GridLayout) {
      self.g = g
      super.init()
    }

    required init?(coder: NSCoder) { fatalError() }
    override var collectionViewContentSize: CGSize { CGSize(width: g.width, height: g.height) }
    override func layoutAttributesForItem(at p: IndexPath) -> UICollectionViewLayoutAttributes? {
      let a = UICollectionViewLayoutAttributes(forCellWith: p)
      a.frame = CGRect(x: g.left(p.item), y: g.top(p.item), width: g.cell, height: g.cell)
      return a
    }

    override func layoutAttributesForElements(in r: CGRect) -> [UICollectionViewLayoutAttributes]? {
      let a = g.at(0, max(0, r.minY)), b = g.at(g.width - 1, max(0, r.maxY))
      return a < 0 ? [] : (a...max(a, b)).compactMap { layoutAttributesForItem(at: IndexPath(item: $0, section: 0)) }
    }
  }
}
