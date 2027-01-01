use super::density::DensityVolume;
use super::v2_density::{decode_noise_layer, DensityProgramV2, Node, SplineNode, OP_BLENDED_NOISE};
use super::v2_noise::NoiseStackV2;
use super::v2_surface::Reader;

#[derive(Clone, Copy, Debug)]
pub struct ParamRange {
    pub min: i64,
    pub max: i64,
}

impl ParamRange {
    #[inline]
    pub fn distance(&self, target: i64) -> i64 {
        let above = target - self.max + 1;
        let below = self.min - target;
        if above > 0 {
            above
        } else if below > 0 {
            below
        } else {
            0
        }
    }
}

#[derive(Clone, Copy, Debug)]
pub struct Params7 {
    pub p: [ParamRange; 7],
}

impl Params7 {
    fn center(&self, d: usize) -> i64 {
        (self.p[d].min + self.p[d].max) / 2
    }

    fn total_magnitude(&self) -> i64 {
        let mut total = 0i64;
        for d in 0..7 {
            total += self.center(d).abs();
        }
        total
    }

    fn cost(&self) -> i64 {
        let mut total = 0i64;
        for d in 0..7 {
            total += (self.p[d].max - self.p[d].min).abs();
        }
        total
    }

    fn distance(&self, target: &[i64; 7]) -> i64 {
        let mut distance = 0i64;
        for i in 0..7 {
            let d = self.p[i].distance(target[i]);
            distance += d * d;
        }
        distance
    }

    fn span_with(&mut self, other: &Params7) {
        for i in 0..7 {
            if other.p[i].min < self.p[i].min {
                self.p[i].min = other.p[i].min;
            }
            if other.p[i].max > self.p[i].max {
                self.p[i].max = other.p[i].max;
            }
        }
    }
}

fn span_of(nodes: &[RNode]) -> Params7 {
    let mut space = nodes[0].params().clone();
    for n in &nodes[1..] {
        space.span_with(n.params());
    }
    space
}

#[derive(Clone)]
struct Leaf {
    params: Params7,
    value: u32,
}

#[derive(Clone)]
enum RNode {
    Leaf(Leaf),
    Sub {
        space: Params7,
        children: Vec<RNode>,
    },
}

impl RNode {
    fn params(&self) -> &Params7 {
        match self {
            RNode::Leaf(l) => &l.params,
            RNode::Sub { space, .. } => space,
        }
    }

    fn bound_distance(&self, target: &[i64; 7]) -> i64 {
        self.params().distance(target)
    }

    fn search<'a>(
        &'a self,
        target: &[i64; 7],
        candidate: Option<&'a Leaf>,
        min_distance: &mut i64,
    ) -> Option<&'a Leaf> {
        match self {
            RNode::Leaf(l) => Some(l),
            RNode::Sub { children, .. } => {
                let mut closest = candidate;
                for child in children {
                    let child_distance = child.bound_distance(target);
                    if *min_distance <= child_distance {
                        continue;
                    }
                    if let RNode::Leaf(leaf) = child {
                        *min_distance = child_distance;
                        closest = Some(leaf);
                    } else if let Some(leaf) = child.search(target, closest, min_distance) {
                        closest = Some(leaf);
                    }
                }
                closest
            }
        }
    }
}

fn sort_nodes(nodes: &mut [RNode], base_dim: usize, absolute: bool) {
    nodes.sort_by(|a, b| {
        for d in 0..7 {
            let dim = (base_dim + d) % 7;
            let ca = a.params().center(dim);
            let cb = b.params().center(dim);
            let ka = if absolute { ca.abs() } else { ca };
            let kb = if absolute { cb.abs() } else { cb };
            if ka != kb {
                return ka.cmp(&kb);
            }
        }
        std::cmp::Ordering::Equal
    });
}

fn bucketize(nodes: Vec<RNode>) -> Vec<Vec<RNode>> {
    let n = nodes.len();
    let expected = 19.0_f64.powf(((n as f64 - 0.01).ln() / 19.0_f64.ln()).floor()) as usize;
    let expected = expected.max(1);
    let mut buckets = Vec::new();
    let mut current = Vec::new();
    for node in nodes {
        current.push(node);
        if current.len() >= expected {
            buckets.push(std::mem::take(&mut current));
        }
    }
    if !current.is_empty() {
        buckets.push(current);
    }
    buckets
}

fn build_tree(mut nodes: Vec<RNode>) -> RNode {
    if nodes.len() == 1 {
        return nodes.remove(0);
    }
    if nodes.len() <= 19 {
        nodes.sort_by(|a, b| {
            a.params()
                .total_magnitude()
                .cmp(&b.params().total_magnitude())
        });
        let space = span_of(&nodes);
        return RNode::Sub {
            space,
            children: nodes,
        };
    }
    let mut min_cost = i64::MAX;
    let mut min_dim = 0usize;
    let mut min_buckets: Vec<Vec<RNode>> = Vec::new();
    for d in 0..7 {
        let mut sorted = nodes.clone();
        sort_nodes(&mut sorted, d, false);
        let buckets = bucketize(sorted);
        let mut total_cost = 0i64;
        for b in &buckets {
            total_cost += span_of(b).cost();
        }
        if total_cost < min_cost {
            min_cost = total_cost;
            min_dim = d;
            min_buckets = buckets;
        }
    }
    let mut bucket_nodes: Vec<RNode> = min_buckets
        .into_iter()
        .map(|b| {
            let space = span_of(&b);
            RNode::Sub { space, children: b }
        })
        .collect();
    sort_nodes(&mut bucket_nodes, min_dim, true);
    let mut built: Vec<RNode> = Vec::with_capacity(bucket_nodes.len());
    for b in bucket_nodes {
        if let RNode::Sub { children, .. } = b {
            built.push(build_tree(children));
        }
    }
    let space = span_of(&built);
    RNode::Sub {
        space,
        children: built,
    }
}

pub struct BiomePlanV2 {
    pub roots: [usize; 6],
    pub program: DensityProgramV2,
    pub entries: Vec<Params7>,
    pub values: Vec<u32>,
    tree: RNode,
}

fn read_stacks(r: &mut Reader) -> Result<Vec<NoiseStackV2>, String> {
    let stack_count = r.u32()? as usize;
    let mut noises = Vec::with_capacity(stack_count);
    for _ in 0..stack_count {
        let layer_count = r.u32()? as usize;
        let mut layers = Vec::with_capacity(layer_count);
        for _ in 0..layer_count {
            let kind = r.u8()?;
            let freq = r.f64()?;
            let amp = r.f32()?;
            let offset_scale = r.f64()?;
            let has_fudge = r.u8()? != 0;
            let fudge = if has_fudge { Some(r.f64()?) } else { None };
            let (lo, hi, raw_perms, raw_offsets) = if kind == 2 {
                let b = r.bytes(256)?;
                let mut perms = [0u8; 256];
                perms.copy_from_slice(b);
                let offsets = [r.f64()?, r.f64()?, r.f64()?];
                (0u64, 0u64, Some(perms), Some(offsets))
            } else {
                (r.u64()?, r.u64()?, None, None)
            };
            let layer = decode_noise_layer(
                kind,
                freq,
                amp,
                offset_scale,
                fudge,
                lo,
                hi,
                raw_perms,
                raw_offsets,
            )
            .ok_or_else(|| "bad noise layer".to_string())?;
            layers.push(layer);
        }
        noises.push(NoiseStackV2 { layers });
    }
    Ok(noises)
}

fn read_nodes(r: &mut Reader) -> Result<Vec<Node>, String> {
    let count = r.u32()? as usize;
    let mut nodes = Vec::with_capacity(count);
    for _ in 0..count {
        let op = r.u8()?;
        let mut a = [0.0_f64; 8];
        for v in a.iter_mut() {
            *v = r.f64()?;
        }
        nodes.push(Node { op, a });
    }
    Ok(nodes)
}

fn read_splines(r: &mut Reader) -> Result<Vec<SplineNode>, String> {
    let count = r.u32()? as usize;
    let mut splines = Vec::with_capacity(count);
    for _ in 0..count {
        let kind = r.u8()?;
        if kind == 0 {
            splines.push(SplineNode::Constant(r.f32()?));
        } else {
            let coordinate = r.u32()? as usize;
            let n = r.u32()? as usize;
            let mut locations = Vec::with_capacity(n);
            for _ in 0..n {
                locations.push(r.f32()?);
            }
            let mut derivatives = Vec::with_capacity(n);
            for _ in 0..n {
                derivatives.push(r.f32()?);
            }
            let mut values = Vec::with_capacity(n);
            for _ in 0..n {
                values.push(r.u32()? as usize);
            }
            splines.push(SplineNode::Multipoint {
                coordinate,
                locations,
                derivatives,
                values,
            });
        }
    }
    Ok(splines)
}

pub fn decode_biome_plan(bytes: &[u8]) -> Result<BiomePlanV2, String> {
    let mut r = Reader::new(bytes);
    let magic = r.bytes(4)?;
    if magic != b"FBV1" {
        return Err("bad biome plan magic".to_string());
    }
    let version = r.u32()?;
    if version != 1 {
        return Err("bad biome plan version".to_string());
    }
    let mut roots = [0usize; 6];
    for root in roots.iter_mut() {
        *root = r.u32()? as usize;
    }
    let mut noises = read_stacks(&mut r)?;
    let nodes = read_nodes(&mut r)?;
    {
        let mut blended_stacks: Vec<bool> = vec![false; noises.len()];
        for n in &nodes {
            if n.op == OP_BLENDED_NOISE {
                for k in 0..3 {
                    let idx = n.a[k] as usize;
                    if idx < blended_stacks.len() {
                        blended_stacks[idx] = true;
                    }
                }
            }
        }
        for (idx, stack) in noises.iter_mut().enumerate() {
            if !blended_stacks[idx] {
                stack.prune_insignificant();
            }
        }
    }
    let splines = read_splines(&mut r)?;
    let entry_count = r.u32()? as usize;
    let mut entries = Vec::with_capacity(entry_count);
    let mut values = Vec::with_capacity(entry_count);
    for _ in 0..entry_count {
        let mut p = [ParamRange { min: 0, max: 0 }; 7];
        for d in 0..6 {
            let min = r.i64()?;
            let max = r.i64()?;
            p[d] = ParamRange { min, max };
        }
        let offset = r.i64()?;
        p[6] = ParamRange {
            min: offset,
            max: offset,
        };
        let biome = r.u32()?;
        entries.push(Params7 { p });
        values.push(biome);
    }
    if entries.is_empty() {
        return Err("empty biome table".to_string());
    }
    let leaves: Vec<RNode> = entries
        .iter()
        .zip(values.iter())
        .map(|(e, v)| {
            RNode::Leaf(Leaf {
                params: *e,
                value: *v,
            })
        })
        .collect();
    let tree = build_tree(leaves);
    Ok(BiomePlanV2 {
        roots,
        program: DensityProgramV2 {
            noises,
            nodes,
            splines,
        },
        entries,
        values,
        tree,
    })
}

#[inline]
fn quantize(v: f32) -> i64 {
    (v * 10000.0_f32) as i64
}

impl BiomePlanV2 {
    #[allow(clippy::too_many_arguments)]
    pub fn resolve(
        &self,
        min_qx: i32,
        min_qy: i32,
        min_qz: i32,
        qx: usize,
        qy: usize,
        qz: usize,
        out: &mut [i32],
    ) -> Result<(), String> {
        let vol = DensityVolume::with_step(qx, qy, qz, min_qx * 4, min_qy * 4, min_qz * 4, 4, 4, 4);
        let len = vol.size();
        if out.len() < len {
            return Err("output too small".to_string());
        }
        thread_local! {
            static BIOME_POOL: std::cell::RefCell<Vec<Vec<f32>>> =
                const { std::cell::RefCell::new(Vec::new()) };
        }
        BIOME_POOL.with(|cell| {
            let mut pool = cell.borrow_mut();
            while pool.len() < self.program.nodes.len() {
                pool.push(Vec::new());
            }
            for p in pool.iter_mut() {
                p.clear();
                p.resize(len, 0.0);
            }
            self.program.eval_volume_roots(&vol, &self.roots, &mut pool);
            let s0 = &pool[self.roots[0]];
            let s1 = &pool[self.roots[1]];
            let s2 = &pool[self.roots[2]];
            let s3 = &pool[self.roots[3]];
            let s4 = &pool[self.roots[4]];
            let s5 = &pool[self.roots[5]];
            let mut last_target = [i64::MIN; 7];
            let mut last_value = 0i32;
            let mut has_last = false;
            for idx in 0..len {
                let target = [
                    quantize(s0[idx]),
                    quantize(s1[idx]),
                    quantize(s2[idx]),
                    quantize(s3[idx]),
                    quantize(s4[idx]),
                    quantize(s5[idx]),
                    0,
                ];
                if has_last && target == last_target {
                    out[idx] = last_value;
                    continue;
                }
                let mut min_distance = i64::MAX;
                let value = self
                    .tree
                    .search(&target, None, &mut min_distance)
                    .unwrap()
                    .value as i32;
                last_target = target;
                last_value = value;
                has_last = true;
                out[idx] = value;
            }
        });
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::worldgen::v2_density::OP_CONSTANT;

    fn constant_node(value: f64) -> Node {
        Node {
            op: OP_CONSTANT,
            a: [value, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0],
        }
    }

    #[test]
    fn resolve_evaluates_all_climate_roots() {
        let mut temp = [ParamRange { min: -10000, max: 10000 }; 7];
        temp[0] = ParamRange { min: 10000, max: 10000 };
        temp[6] = ParamRange { min: 0, max: 0 };
        let mut other_temp = temp;
        other_temp[0] = ParamRange { min: 0, max: 0 };
        let entries = vec![Params7 { p: temp }, Params7 { p: other_temp }];
        let values = vec![101, 202];
        let leaves = entries
            .iter()
            .zip(values.iter())
            .map(|(entry, value)| {
                RNode::Leaf(Leaf {
                    params: *entry,
                    value: *value,
                })
            })
            .collect();
        let plan = BiomePlanV2 {
            roots: [0, 1, 1, 1, 1, 1],
            program: DensityProgramV2 {
                noises: Vec::new(),
                nodes: vec![constant_node(1.0), constant_node(0.0)],
                splines: Vec::new(),
            },
            entries,
            values,
            tree: build_tree(leaves),
        };
        let mut out = [0i32; 1];
        plan.resolve(0, 0, 0, 1, 1, 1, &mut out).unwrap();
        assert_eq!([101], out);
    }
}
