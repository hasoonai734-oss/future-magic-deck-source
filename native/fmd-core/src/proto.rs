//! Test 22 (K1): steamauth/Proto.kt `ProtoMessage.parse` (protobuf wire decoding of network data).
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Field {
    /// wire types 0 and 1 (Kotlin Long)
    Long(i64),
    /// wire type 2 (Kotlin ByteArray)
    Bytes(Vec<u8>),
    /// wire type 5 (Kotlin Int)
    Int(i32),
}

/// Fields in first-seen order, each with its values in order; Err is the Kotlin exception message
/// (IllegalArgumentException).
pub fn parse(data: &[u8]) -> Result<Vec<(i32, Vec<Field>)>, &'static str> {
    let mut fields: Vec<(i32, Vec<Field>)> = Vec::new();
    let mut i = 0usize;
    let varint = |i: &mut usize| -> Result<i64, &'static str> {
        let mut shift = 0u32;
        let mut result = 0i64;
        loop {
            if *i >= data.len() {
                return Err("truncated varint");
            }
            let b = i64::from(data[*i]);
            *i += 1;
            result |= (b & 0x7F).wrapping_shl(shift);
            if b & 0x80 == 0 {
                return Ok(result);
            }
            shift += 7;
            if shift >= 70 {
                return Err("varint too long");
            }
        }
    };
    while i < data.len() {
        let key = varint(&mut i)?;
        let field = ((key as u64) >> 3) as i32;
        let value = match key & 7 {
            0 => Field::Long(varint(&mut i)?),
            1 => {
                if i + 8 > data.len() {
                    return Err("Failed requirement.");
                }
                let mut b = [0u8; 8];
                b.copy_from_slice(&data[i..i + 8]);
                i += 8;
                Field::Long(i64::from_le_bytes(b))
            }
            2 => {
                let len = varint(&mut i)?;
                if len < 0 || len > (data.len() - i) as i64 {
                    return Err("bad length");
                }
                let n = len as usize;
                let v = data[i..i + n].to_vec();
                i += n;
                Field::Bytes(v)
            }
            5 => {
                if i + 4 > data.len() {
                    return Err("Failed requirement.");
                }
                let v = i32::from_le_bytes([data[i], data[i + 1], data[i + 2], data[i + 3]]);
                i += 4;
                Field::Int(v)
            }
            _ => return Err("unsupported wire type"),
        };
        match fields.iter_mut().find(|(f, _)| *f == field) {
            Some((_, list)) => list.push(value),
            None => fields.push((field, vec![value])),
        }
    }
    Ok(fields)
}

/// The JNI wire form: per value `field:i32 kind:u8 len:u32 payload` (kind 0 long, 1 bytes, 2 int),
/// little-endian, after a status byte 0; on error the status byte 0xFF followed by the message.
/// (Test 22: the status byte is always there; without it a field number with low byte 0xFF read as an error.)
pub fn encode(result: &Result<Vec<(i32, Vec<Field>)>, &'static str>) -> Vec<u8> {
    let mut out = Vec::new();
    match result {
        Err(msg) => {
            out.push(0xFF);
            out.extend_from_slice(msg.as_bytes());
        }
        Ok(fields) => {
            out.push(0);
            for (field, values) in fields {
                for v in values {
                    out.extend_from_slice(&field.to_le_bytes());
                    let (kind, payload): (u8, Vec<u8>) = match v {
                        Field::Long(x) => (0, x.to_le_bytes().to_vec()),
                        Field::Bytes(b) => (1, b.clone()),
                        Field::Int(x) => (2, x.to_le_bytes().to_vec()),
                    };
                    out.push(kind);
                    out.extend_from_slice(&(payload.len() as u32).to_le_bytes());
                    out.extend_from_slice(&payload);
                }
            }
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn decodes_each_wire_type() {
        let data = [0x08, 0x96, 0x01, 0x12, 0x02, b'h', b'i', 0x1d, 1, 0, 0, 0, 0x08, 0x01];
        let f = parse(&data).unwrap();
        assert_eq!(f[0], (1, vec![Field::Long(150), Field::Long(1)]));
        assert_eq!(f[1], (2, vec![Field::Bytes(b"hi".to_vec())]));
        assert_eq!(f[2], (3, vec![Field::Int(1)]));
    }

    #[test]
    fn errors_carry_the_kotlin_messages() {
        assert_eq!(parse(&[0x80]), Err("truncated varint"));
        assert_eq!(parse(&[0x0a, 0x05]), Err("bad length"));
        assert_eq!(parse(&[0x0b]), Err("unsupported wire type"));
        assert_eq!(parse(&[0x09, 1]), Err("Failed requirement."));
        assert_eq!(parse(&[0x08, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0x01]), Err("varint too long"));
    }
}
